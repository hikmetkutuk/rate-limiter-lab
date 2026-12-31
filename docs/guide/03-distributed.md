# 3. Dağıtık sürüm

Önceki: [HTTP ve katmanlar](02-http-and-layers.md) · [README](../../README.md) · Sonraki: [İstemci](04-client.md)

## Sorun: limit instance sayısıyla çarpılır

Sayaç her instance'ın kendi belleğindeyse limit de instance başınadır. `scripts/demo.sh distributed` limit 10 iken 30
istek gönderir ve iki modu karşılaştırır:

```text
30 anonymous requests, limit 10, two instances
Starting app1 and app2 with RATELIMIT_STORE=memory ...
ok: allowed with in-memory counters = 20
Starting app1 and app2 with RATELIMIT_STORE=redis ...
ok: allowed with Redis counters = 10
```

`RedisSharedLimitTest.twoInstancesShareTheLimitOnlyInRedis` aynı sonucu testte gösterir.

## Neden GET + SET yetmez?

Sayacı Redis'e taşımak tek başına yetmez. İki istek aynı anda `GET` ile 99 okursa ikisi de geçer ve ikisi de 100
yazar. Aşağıdaki komut geçici bir Redis'te 16 işçiye 100'er istek yaptırır. Limit 100'dür, `wc -l` geçen istekleri sayar:

```sh
docker run --rm redis:8.12.2-alpine sh -c '
  redis-server --save "" --daemonize yes >/dev/null; sleep 1
  worker() {
    for i in $(seq 100); do
      count=$(redis-cli GET hits)
      if [ "${count:-0}" -lt 100 ]; then
        redis-cli SET hits $((${count:-0} + 1)) >/dev/null
        echo allowed
      fi
    done
  }
  for w in $(seq 16); do worker & done | wc -l'
```

Üç çalıştırmada 877, 897 ve 863 istek geçti. Sayı her seferinde değişir.

Lua sürümünde aynı yük (16 bağlantı, 100'er istek) her zaman tam 100 isteği geçirir
(`RedisSharedLimitTest.concurrentInstancesNeverExceedTheLimit`).

## Çözüm: Lua script'i

Redis bir script'i bitirmeden başka komut çalıştırmaz. Okuma, hesap ve yazma tek adım olur.

| Script | Redis hash alanları |
|---|---|
| [`token_bucket.lua`](../../app/src/main/resources/scripts/token_bucket.lua) | `tokens`, `ts` |
| [`sliding_window_counter.lua`](../../app/src/main/resources/scripts/sliding_window_counter.lua) | `start`, `prev`, `cur` |

`MULTI`/`EXEC` de komutları kesintisiz çalıştırır, ama komutlar sıraya alınırken sonuçları görülmez. "Jeton varsa düş"
kararı okunan değere bağlı olduğu için `WATCH` ile izleyip çakışmada baştan denemek gerekir. Yoğun bir anahtarda bu
denemeler artar.

Script'ler `core`'daki sınıflarla aynı kararı verir.
[`RedisRateLimiterTest`](../../app/src/test/java/com/hikmetkutuk/ratelimiter/app/ratelimit/redis/RedisRateLimiterTest.java)
ikisine aynı saati ve aynı istekleri verip sonuçları karşılaştırır.

Öteki üç algoritmanın Redis sürümü yok. Redis modunda bir katmana bunlardan biri yazılırsa uygulama açılmaz.

## Ayrıntılar

**Saat.** Script zamanı Redis'in `TIME` komutundan alır. Instance'ların saatleri birbirinden kaysa da sonuç değişmez.

**Anahtar.** Biçim `rl:<katman>:<algoritma>:<kimlik>` şeklindedir, örneğin `rl:plan:token-bucket:client:acme`. Kimlik
olarak istemcinin adı yazılır, ham API anahtarı yazılmaz. Her çağrı tek anahtara dokunduğu için Redis Cluster'ın "aynı
script'in anahtarları aynı slotta olmalı" kuralına takılmaz.

**Temizlik.** Her çağrı anahtarın TTL'ini, durumun başlangıca döneceği ana ayarlar. Dolan kovanın anahtarını Redis siler,
`evictIdle()` Redis sürümünde bir şey yapmaz.

## Redis cevap vermezse

Komut ve bağlantı zaman aşımı 200 ms'dir. Süre dolunca `ratelimit.redis-failure` ayarı karar verir:

| Ayar | İstek | Sonucu |
|---|---|---|
| `fail-open` (varsayılan) | Geçer, `x-ratelimit-*` yazılmaz | Hizmet sürer, kesinti boyunca limit yoktur |
| `fail-closed` | 503 alır | Limit aşılmaz, ama Redis kesintisi API kesintisine dönüşür |

Limit yalnızca adil paylaşım içinse `fail-open` uygundur. Giriş denemesi sınırlamak gibi bir güvenlik önlemiyse
`fail-closed` düşünülmelidir.

`fail-open`'ın bir yan etkisi daha var. İlk katman hata verince sonraki adımlar atlanır, API anahtarı da denetlenmez.
Bilinmeyen anahtar kesinti sırasında 401 almadan geçer.

Hatalar `ratelimit_redis_errors_total` sayacında görünür, log'a dakikada en çok bir uyarı yazılır. Health denetimi
Redis'e bakmaz. Baksaydı Redis kesintisinde bütün instance'lar sağlıksız görünür ve devreden çıkarılırdı.

Üçüncü bir seçenek, kesintide `limit / instance sayısı` ile çalışan bellek içi bir yedek limiter'dır. Bu repoda
uygulanmadı.

## Redis'siz seçenekler

**Yerel sayaç ve senkronizasyon.** Her instance kendi belleğinde sayar, toplamı belirli aralıklarla ortak depoya yazar.
İstek başına ağ çağrısı kalkar, iki senkronizasyon arasında limit aşılabilir.

**Sticky session.** Load balancer aynı istemciyi hep aynı instance'a gönderir, yerel sayaç yeterli olur. Instance
eklenince ya da düşünce istemciler yer değiştirir ve sayaçları sıfırdan başlar.

## Production'da hazır kütüphane

Bu repo algoritmaları göstermek için onları sıfırdan yazıyor. Kendi projen için iki kütüphaneye bakabilirsin (Aralık
2026'daki sürümleriyle):

- **Bucket4j 8.23.0** token bucket uygular ve Lettuce üzerinden Redis ile paylaşılabilir. Lua yerine karşılaştır ve
  değiştir (CAS) yöntemini kullanır.
- **Resilience4j 2.4.0** içindeki `RateLimiter` yalnızca süreç içinde sayar, instance'lar arasında paylaşılmaz.
