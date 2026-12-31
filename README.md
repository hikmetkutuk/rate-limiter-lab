# Rate Limiter Lab

[![CI](https://img.shields.io/github/actions/workflow/status/hikmetkutuk/rate-limiter-lab/ci.yaml?branch=main&logo=githubactions&logoColor=white&label=CI&style=for-the-badge)](https://github.com/hikmetkutuk/rate-limiter-lab/actions/workflows/ci.yaml)
![GitHub repo size](https://img.shields.io/github/repo-size/hikmetkutuk/rate-limiter-lab?color=inactive&logo=github&style=for-the-badge)
[![License: MIT](https://img.shields.io/static/v1?label=License&message=MIT&color=3DA639&style=for-the-badge)](LICENSE)

![Java 25](https://img.shields.io/static/v1?logo=openjdk&logoColor=white&label=Java&message=25&color=E76F00&style=for-the-badge)
![Spring Boot 4.2](https://img.shields.io/static/v1?logo=springboot&logoColor=white&label=Spring%20Boot&message=4.2&color=6DB33F&style=for-the-badge)
![Redis 8.12](https://img.shields.io/static/v1?logo=redis&logoColor=white&label=Redis&message=8.12&color=DC382D&style=for-the-badge)
![Nginx 1.30](https://img.shields.io/static/v1?logo=nginx&logoColor=white&label=Nginx&message=1.30&color=009639&style=for-the-badge)
![Docker Compose](https://img.shields.io/static/v1?logo=docker&logoColor=white&label=Docker&message=Compose&color=2496ED&style=for-the-badge)


> **English summary:** Rate limiting in Java 25 and Spring Boot: five algorithms written from scratch, layered
> limits, shared counters with Redis + Lua, two instances behind Nginx and a retrying HTTP client. The code is in
> English; the guide is in Turkish and accompanies a Turkish blog post.

Bu repo, [Rate Limiting: Algoritmalar, Trade-off'lar ve Production'da Uygulama][yazi] yazısının çalışan kodudur.
Yazıdaki bir kavramın kodda nerede olduğunu [okuma yolundan](#okuma-yolu) bulabilirsin.

## Hızlı başlangıç

Yığını çalıştırmak için yalnızca Docker gerekir:

```sh
docker compose up -d --build --wait
scripts/demo.sh anonymous
```

`demo.sh`, API anahtarı olmadan 11 istek gönderir. Anonim planın limiti 10 olduğu için sonuncusu reddedilir:

```text
 1  200  limit=10 remaining=9 retry-after=
 …
10  200  limit=10 remaining=0 retry-after=
11  429  limit=10 remaining=0 retry-after=6
ok: status of request 11 = 429
{"error":{"code":"rate_limit_exceeded","message":"Rate limit exceeded. Retry after 6 seconds."}}
```

Öteki senaryolar:

| Komut | Gösterdiği |
|---|---|
| `scripts/demo.sh plans` | Anonim, free ve pro planların farklı limitleri |
| `scripts/demo.sh payments` | 6. `POST` 429 alırken `GET`'in geçmesi |
| `scripts/demo.sh invalid-key` | Bilinmeyen API anahtarına 401 |
| `scripts/demo.sh playground token-bucket` | Tek bir algoritma (beşi de denenebilir) |
| `scripts/demo.sh distributed` | İki instance'ta bellek içi ve Redis sayaçlarının farkı |
| `scripts/demo.sh client herd` | Jitter'ın yeniden denemeleri dağıtması (yığın gerekmez, Java 25 gerekir) |
| `scripts/demo.sh client payments` | 429 alıp bekleyen Java istemcisi (Java 25 gerekir) |

`anonymous`, `plans`, `payments`, `distributed` ve `client payments` önce demo Redis'ini boşaltır. İş bitince
yığını `docker compose down` ile kapat.

Geliştirme için Java 25 gerekir. Redis testleri Testcontainers kullandığından testler çalışırken Docker da açık
olmalı:

```sh
./gradlew spotlessCheck build   # biçim denetimi, derleme ve bütün testler
./gradlew :app:bootRun          # tek instance, bellek içi sayaçlar, http://localhost:8080
```

## Proje yapısı

```mermaid
graph LR
    Client["client<br/>backoff + jitter"] --> Nginx["Nginx<br/>127.0.0.1:8080"]
    Nginx --> App1["app1"]
    Nginx --> App2["app2"]
    App1 --> Redis[("Redis<br/>Lua script'leri")]
    App2 --> Redis
```

| Yol | İçerik |
|---|---|
| [`core/`](core/src/main/java/com/hikmetkutuk/ratelimiter/core) | `RateLimiter` arayüzü ve beş algoritma. Saf Java, çalışma zamanı bağımlılığı yok |
| [`app/`](app/src/main/java/com/hikmetkutuk/ratelimiter/app) | Spring Boot uygulaması: filtre, katmanlar, Redis limiter'ları, metrikler, demo API |
| [`client/`](client/src/main/java/com/hikmetkutuk/ratelimiter/client) | `java.net.http` üzerine yeniden deneyen istemci. Saf Java |
| [`compose.yaml`](compose.yaml), [`docker/`](docker) | Redis, iki instance ve Nginx |
| [`docs/adr/`](docs/adr) | Teknik yığın ve modül kararı |

## Okuma yolu

| Yazıdaki konu | Rehber | Kod | Test | Komut |
|---|---|---|---|---|
| Beş algoritma | [01](docs/guide/01-algorithms.md) | [`core`](core/src/main/java/com/hikmetkutuk/ratelimiter/core) | [`RateLimiterContractTest`](core/src/test/java/com/hikmetkutuk/ratelimiter/core/RateLimiterContractTest.java) | `scripts/demo.sh playground <algoritma>` |
| Header'lar ve 429 | [02](docs/guide/02-http-and-layers.md) | [`RateLimitFilter`](app/src/main/java/com/hikmetkutuk/ratelimiter/app/ratelimit/RateLimitFilter.java) | [`RateLimitFilterTest`](app/src/test/java/com/hikmetkutuk/ratelimiter/app/ratelimit/RateLimitFilterTest.java) | `scripts/demo.sh anonymous` |
| Neye göre limit | [02](docs/guide/02-http-and-layers.md#katmanlar) | [`RateLimitPolicy`](app/src/main/java/com/hikmetkutuk/ratelimiter/app/ratelimit/RateLimitPolicy.java), [`application.yaml`](app/src/main/resources/application.yaml) | [`RateLimitFilterTest`](app/src/test/java/com/hikmetkutuk/ratelimiter/app/ratelimit/RateLimitFilterTest.java) | `scripts/demo.sh plans`, `payments` |
| Dağıtık rate limiting | [03](docs/guide/03-distributed.md) | [`scripts/*.lua`](app/src/main/resources/scripts), [`RedisRateLimiter`](app/src/main/java/com/hikmetkutuk/ratelimiter/app/ratelimit/redis/RedisRateLimiter.java) | [`RedisSharedLimitTest`](app/src/test/java/com/hikmetkutuk/ratelimiter/app/ratelimit/redis/RedisSharedLimitTest.java) | `scripts/demo.sh distributed` |
| İstemci tarafı | [04](docs/guide/04-client.md) | [`RetryingHttpClient`](client/src/main/java/com/hikmetkutuk/ratelimiter/client/RetryingHttpClient.java) | [`RetryingHttpClientTest`](client/src/test/java/com/hikmetkutuk/ratelimiter/client/RetryingHttpClientTest.java) | `scripts/demo.sh client herd`, `payments` |

## Algoritmaların karşılaştırması

"Sınırda geçen" sütunu `RateLimiterContractTest.boundaryBurst` testinin sonucudur. Limit dakikada 10 iken 59,9.
saniyede 15, 60,0. saniyede 15 istek daha gelir.

| Algoritma | Sınırda geçen | Anahtar başına durum | Redis sürümü |
|---|---|---|---|
| [Fixed window](core/src/main/java/com/hikmetkutuk/ratelimiter/core/FixedWindowRateLimiter.java) | 20 | Pencere başlangıcı ve sayaç | Yok |
| [Sliding window log](core/src/main/java/com/hikmetkutuk/ratelimiter/core/SlidingWindowLogRateLimiter.java) | 10 | En çok `limit` kadar zaman damgası | Yok |
| [Sliding window counter](core/src/main/java/com/hikmetkutuk/ratelimiter/core/SlidingWindowCounterRateLimiter.java) | 10 | Pencere başlangıcı ve iki sayaç | [Var](app/src/main/resources/scripts/sliding_window_counter.lua) |
| [Token bucket](core/src/main/java/com/hikmetkutuk/ratelimiter/core/TokenBucketRateLimiter.java) | 10 | Jeton sayısı ve son dolum anı | [Var](app/src/main/resources/scripts/token_bucket.lua) |
| [Leaky bucket (sayaç)](core/src/main/java/com/hikmetkutuk/ratelimiter/core/LeakyBucketRateLimiter.java) | 10 | Su seviyesi ve son boşalma anı | Yok |

## Hangisini seçmeli?

| Durum | Seçim |
|---|---|
| Kısa patlamalara izin verip ortalama hızı sınırlamak | Token bucket. Kapasite patlamayı, dolum hızı ortalamayı belirler |
| Anahtar başına az bellekle pencere başına limit | Sliding window counter. Önceki pencereyi yaklaşık hesaplar |
| Her pencerede kesin sayım | Sliding window log. Bellek limitle birlikte büyür |
| En basit sayaç, sınırda iki kat geçiş kabul edilebilir | Fixed window |
| Sabit hızla işlemek, fazlasını bekletmek | Leaky bucket'ın kuyruk modeli. Bu repoda yok |
| Birden çok instance | Paylaşılan sayaç, burada Redis + Lua |

Reddetmek tek seçenek değildir. **Soft limit**, limiti aşan istekleri belirli bir eşiğe kadar geçirir, uyarı header'ları
döndürür ve olayı log'a yazar. **Throttling** ise istekleri kuyruğa alıp yavaşlatır, leaky bucket'ın kuyruk modeli
budur. Bu repo yalnızca reddeden limitleri uygular.

## Gerçek dünya örnekleri

Stripe uç noktaya göre farklı limitler kullanır, istemciye de backoff, jitter ve token bucket önerir. Buradaki
`endpoint` katmanı ilk fikrin küçük bir örneğidir. GitHub kimlikli ve kimliksiz isteklere farklı kota verir; `plan`
katmanı aynı ayrımı yapar. Yazı bu ikisini OpenAI ve Cloudflare ile birlikte [ayrıntılı anlatıyor][yazi].

## Bilinçli sınırlar

- API anahtarları kimlik doğrulama değildir. `demo-free-key` ve `demo-pro-key` herkese açık demo değerleridir ve
  yalnızca plan seçer.
- Ödemeler her instance'ın kendi belleğinde durur ve instance başına son 1000 kayıt tutulur. Nginx istekleri
  sırayla dağıttığı için iki ayrı ödeme `pay_1` kimliğini alabilir, `GET` de her seferinde farklı liste
  döndürebilir. Redis'te paylaşılan yalnızca limit sayaçlarıdır.
- Yığının açtığı bütün portlar `127.0.0.1`'e bağlıdır. Yönetim portlarında (9091 ve 9092) kimlik doğrulama yoktur.
- Redis'e ulaşılamadığında varsayılan ayar isteği geçirir, yani kesinti boyunca limit uygulanmaz.
  [Ayrıntısı 03'te](docs/guide/03-distributed.md#redis-cevap-vermezse).
- Leaky bucket'ın kuyruk modeli, soft limit, idempotency anahtarı ve jeton (kaynak) bazlı limit uygulanmadı.

## Lisans

Kod [MIT](LICENSE) lisanslıdır. Yığının kullandığı Redis 8'in lisansı RSALv2 / SSPLv1 / AGPLv3'tür. BSD lisanslı
Valkey bir alternatiftir, ama buradaki testler yalnızca Redis ile çalışır.

[yazi]: https://hikmetkutuk.com/blog/rate-limiting-algoritmalari-ve-production-uygulamasi
