# 4. İstemci

Önceki: [Dağıtık sürüm](03-distributed.md) · [README](../../README.md)

[`RetryingHttpClient`](../../client/src/main/java/com/hikmetkutuk/ratelimiter/client/RetryingHttpClient.java),
JDK'nın `HttpClient`'ını sarar ve 429 alınca bekleyip yeniden dener:

```java
var client = RetryingHttpClient.builder(http).build();
HttpResponse<String> response = client.send(request, BodyHandlers.ofString());
```

Varsayılan politika en çok 4 deneme yapar. Taban bekleme 500 ms, tek bir beklemenin üst sınırı 30 saniyedir.

## Neden jitter?

Aynı anda reddedilen istemciler aynı süre beklerse aynı anda geri gelir ve yine reddedilir. Jitter beklemeye rastgelelik
katar. [`Jitter`](../../client/src/main/java/com/hikmetkutuk/ratelimiter/client/Jitter.java) iki biçimini içerir (`n`
sıfırdan başlar):

| Mod | Formül | İlk bekleme |
|---|---|---|
| `FULL` (varsayılan) | `rastgele(0, min(maks, taban × 2^n))` | 0–500 ms |
| `ADDITIVE` (yazıdaki) | `min(taban × 2^n + rastgele(0, 1000 ms), maks)` | 500–1500 ms |

Rastgelelik olmadan bekleme 500, 1000, 2000, 4000, 8000 ve 16000 ms diye katlanır, sonra 30 saniyede kalır
(`BackoffCalculatorTest.exponentialDoublesFromTheBaseUpToTheCap`).

`scripts/demo.sh client herd` aynı anda 429 alan 100 istemcinin ilk yeniden deneme anlarını çizer. Bir çalıştırmanın
sıfır olmayan satırları (rastgele sayı üretecinin tohumu sabit):

```text
NO_JITTER (# = 2 clients)
  500 ms | ################################################## 100

ADDITIVE (# = 2 clients)
  500 ms | ####                                                 8
  600 ms | #####                                               10
  700 ms | #######                                             14
  800 ms | ####                                                 8
  900 ms | ###                                                  7
 1000 ms | #####                                               10
 1100 ms | #######                                             14
 1200 ms | #####                                               10
 1300 ms | ####                                                 9
 1400 ms | #####                                               10

FULL (# = 2 clients)
    0 ms | ########                                            17
  100 ms | ##########                                          20
  200 ms | ############                                        24
  300 ms | ########                                            16
  400 ms | ###########                                         22
  500 ms |                                                      1
```

İlk denemede `ADDITIVE` daha geniş bir aralığa yayar, çünkü rastgele kısmı sabit 1000 ms'dir. `FULL`'ün aralığı ise her
denemede ikiye katlanır ve üçüncü beklemede 0–2000 ms olur. Varsayılanın `FULL` olma nedeni budur. Karşılığında bazı
istemciler neredeyse hiç beklemeden döner.

## Retry-After varsa

Sunucu süreyi söylediyse istemci tahmin yürütmez ve `Retry-After + rastgele(0, taban)` kadar bekler. Rastgele kısım
burada da istemcileri birbirinden ayırır.

- Header saniye ya da HTTP tarihi olabilir. Okunamıyorsa backoff kullanılır.
- Süre 30 saniyeyi aşıyorsa istemci beklemez, 429'u çağırana döndürür.
- `x-ratelimit-reset` okunmaz. O değer kotanın tamamen dolduğu andır, tek bir istek için çoğu zaman gereğinden geçtir.

`scripts/demo.sh client payments` art arda 8 ödeme gönderir, limit 5'tir. Bir çalıştırmada (gövdeler kısaltıldı):

```text
payment 5 -> 201 {"id":"pay_3",…}
INFO POST http://localhost:8080/api/payments -> 429 (Retry-After 2); retry 1/3 in 2036 ms
payment 6 -> 201 {"id":"pay_4",…}
INFO POST http://localhost:8080/api/payments -> 429 (Retry-After 2); retry 1/3 in 2144 ms
payment 7 -> 201 {"id":"pay_5",…}
```

Beşinci ödemenin kimliğinin `pay_3` olması hata değildir. Her instance ödemeleri kendi belleğinde numaralar.

## Ne yeniden denenir?

| Sonuç | `GET`, `HEAD`, `PUT`, `DELETE`, `OPTIONS` | `POST` ve diğerleri |
|---|---|---|
| 429 | Evet | Evet |
| 503 | Evet | Hayır |
| `IOException` (bağlantı hatası, zaman aşımı) | Evet | Hayır |
| Diğer durum kodları | Hayır | Hayır |

Bu sunucuda 429'u filtre üretir ve istek controller'a ulaşmaz. Ödeme oluşmadığı için `POST` güvenle yinelenebilir.
Bağlantı hatasında ise ödemenin oluşup oluşmadığı bilinemez.

### Idempotency anahtarı

`POST`'u bağlantı hatasından sonra da yineleyebilmek için sunucunun aynı işlemi tanıması gerekir. İstemci işlem başına
bir anahtar üretir ve bütün denemelerde aynısını gönderir:

```java
String key = UUID.randomUUID().toString(); // işlem başına bir kez, deneme başına değil
HttpRequest request =
    HttpRequest.newBuilder(uri).header("Idempotency-Key", key).POST(body).build();
```

Sunucu bu anahtarla gelen ilk isteğin yanıtını saklar, sonrakilere aynı yanıtı döndürür. Demo API bunu uygulamadığı için
`RetryingHttpClient` de böyle bir header eklemez.

## Kendi kodunda kullanırken

- `send` çağıran iş parçacığını bekletir. Varsayılan politikada yalnızca beklemeler en kötü durumda yaklaşık 92 saniye
  sürer. Daha kısa bir süre gerekiyorsa `RetryPolicy`'yi küçült.
- Zaman aşımlarını `HttpClient` ve `HttpRequest` üzerinde sen ver. Verilmezse cevap vermeyen sunucu çağrıyı süresiz
  bekletir.
- Gövde yeniden gönderilebilir olmalı. `ofString` ve `ofByteArray` uygundur, tek kullanımlık bir akış değildir.
- `sendAsync` karşılığı yok. Asenkron kodda `Thread.sleep` yerine zamanlanmış bir görev gerekir.
- Hazır çözüm arıyorsan Resilience4j'nin `Retry` modülüne bakabilirsin.

İstemci 429'u beklemeden kendi hızını da sınırlayabilir. Stripe bunun için istemci tarafında token bucket önerir.
`core` modülündeki `TokenBucketRateLimiter` bu işe uygundur, ama `client` modülü onu kullanmaz.
