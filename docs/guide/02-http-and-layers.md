# 2. HTTP ve katmanlar

Önceki: [Algoritmalar](01-algorithms.md) · [README](../../README.md) · Sonraki: [Dağıtık sürüm](03-distributed.md)

Limitleri tek bir servlet filtresi uygular
([`RateLimitFilter`](../../app/src/main/java/com/hikmetkutuk/ratelimiter/app/ratelimit/RateLimitFilter.java)). Filtre
`/api/**` ve `/demo/**` yollarında, istek Spring MVC'ye ulaşmadan çalışır. Bu yüzden `/api` altındaki var olmayan yollar
da kota harcar.

## Yanıt

Geçen bir isteğin yanıtı:

```console
$ curl -i http://localhost:8080/api/payments
HTTP/1.1 200
x-ratelimit-limit: 10
x-ratelimit-remaining: 9
x-ratelimit-reset: 1798702495
…
```

Limit aşılınca durum 429 olur, `Retry-After` header'ı ve bir JSON gövdesi eklenir:

```json
{"error":{"code":"rate_limit_exceeded","message":"Rate limit exceeded. Retry after 6 seconds."}}
```

401 ve 503 yanıtları da aynı `error.code` ve `error.message` yapısını kullanır. Bekleme süresini mesajdan değil
`Retry-After` header'ından oku.

Spring'in hata biçimi `ProblemDetail` (RFC 9457) yerine bu sade gövde kullanılıyor. Hatalarını zaten `ProblemDetail` ile
dönen bir API'de 429'un da aynı biçimde olması daha tutarlı olur.

`x-ratelimit-*` yaygın ama standart olmayan adlardır. IETF'nin `RateLimit` ve `RateLimit-Policy` header taslağı bu
repoda uygulanmadı.

## Katmanlar

```mermaid
flowchart TD
    R["İstek /api/**"] --> IP{"ip<br/>300 / dk"}
    IP -- aşıldı --> X["429"]
    IP -- geçti --> K{"X-API-Key<br/>biliniyor mu?"}
    K -- bilinmeyen anahtar --> U["401"]
    K -- "biliniyor ya da yok" --> P{"plan<br/>anonymous / free / pro"}
    P -- aşıldı --> X
    P -- geçti --> E{"endpoint<br/>yalnızca POST /api/payments"}
    E -- aşıldı --> X
    E -- "geçti ya da uygulanmaz" --> C["Controller"]
```

| Sıra | Katman | Kimi sayar | Algoritma | Limit |
|---|---|---|---|---|
| 1 | `ip` | İstemci IP'si | Sliding window counter | Dakikada 300 |
| 2 | `plan` | API anahtarının istemcisi, anahtar yoksa IP | Token bucket | anonymous 10 (dakikada 10 dolar), free 20 (30), pro 60 (120) |
| 3 | `endpoint` | Aynı kimlik ve uç nokta | Token bucket | 5 (dakikada 30 dolar) |

Katmanlar [`application.yaml`](../../app/src/main/resources/application.yaml) içinde tanımlıdır. Bilinmeyen algoritma,
eksik plan ya da Redis'te karşılığı olmayan algoritma gibi hatalar uygulamayı açılışta durdurur.

Dört davranış ilk bakışta şaşırtabilir:

- **Header'lar tek katmanı gösterir.** Geçen istekte `remaining` değeri en düşük olan, reddedilen istekte reddeden katman
  yazılır. `POST /api/payments` bu yüzden `limit: 5`, aynı istemcinin `GET` isteği `limit: 20` döndürür.
- **Harcanan jeton geri verilmez.** `endpoint` katmanı isteği reddettiğinde `ip` ve `plan` kotaları düşmüş olur. Geri
  vermek ayrı bir adım olurdu ve o arada gelen istekler yanlış kotayı görürdü.
- **Bilinmeyen anahtar da sayılır.** 401, IP katmanından sonra döner. Böylece anahtar deneyen biri IP limitine takılır.
- **`HEAD`, `GET` sayılır.** Ayrı kotası olsaydı limiti dolanmanın bir yolu olurdu.

`scripts/demo.sh payments` ilk davranışı gösterir (bir çalıştırmada):

```text
POST 5  201  limit=5 remaining=0 retry-after=
POST 6  429  limit=5 remaining=0 retry-after=2
GET     200  limit=20 remaining=13 retry-after=
```

`scripts/demo.sh plans` çıktısında pro planı 60 yerine 61 istek geçirebilir. İstekler sürerken kova saniyede 2 jeton
dolduğu için bu beklenen bir sonuçtur.

### Filtre yerine anotasyon

Limit, controller metoduna konan bir `@RateLimit` anotasyonuyla da tanımlanabilirdi. Kural kodun yanında dururdu, ama
filtrenin gördüğü bilinmeyen yollar kapsam dışında kalırdı ve limit değiştirmek yeniden derleme isterdi.

## İstemci IP'si

Proxy arkasındaki uygulama bağlantıyı proxy'den alır, gerçek adres `X-Forwarded-For` header'ında gelir. Bu header'ı
istemci de yazabilir. Her gelen değere güvenen bir uygulamada saldırgan her istekte yeni bir IP uydurup limiti aşar.

Burada iki önlem var:

- [`nginx.conf`](../../docker/nginx.conf) header'ı `$remote_addr` ile ezer, istemcinin yazdığı değer uygulamaya ulaşmaz.
- Tomcat header'ı yalnızca `server.tomcat.remoteip.internal-proxies` listesindeki adreslerden kabul eder.
  [`ForwardedHeaderTest`](../../app/src/test/java/com/hikmetkutuk/ratelimiter/app/ratelimit/ForwardedHeaderTest.java)
  güvenilen ve güvenilmeyen iki durumu da dener.

> [!WARNING]
> Demodaki liste loopback adreslerini ve bütün özel ağları kapsar. Bu ağlardan uygulamaya doğrudan erişebilen herkes
> kendi IP'sini seçebilir. Production'da listeyi kendi proxy'lerinin adresleriyle sınırla.

## Oyun alanı

`GET /demo/{algorithm}` beş algoritmayı ayrı ayrı denemek içindir. Yukarıdaki katmanlar burada uygulanmaz. Limit IP ve
algoritma başına 10 saniyede 5'tir, sayaçlar Redis modunda da bellekte kalır.

## Metrikler

Actuator ayrı bir porttadır ve Nginx üzerinden açılmaz. Compose yığınında `app1` 9091, `app2` 9092'dedir:

```console
$ curl -s http://127.0.0.1:9091/actuator/prometheus | grep '^ratelimit'
ratelimit_evicted_keys_total 0.0
ratelimit_redis_errors_total 0.0
ratelimit_requests_total{algorithm="token-bucket",layer="plan",outcome="allowed"} 12.0
ratelimit_requests_total{algorithm="token-bucket",layer="plan",outcome="rejected"} 10.0
…
```

Etiketler katman, algoritma ve sonuçtan ibarettir. IP ya da istemci kimliği etiket olsaydı her yeni istemci yeni bir zaman
serisi açardı. Ham API anahtarı metriğe, log'a ve Redis'e yazılmaz.
