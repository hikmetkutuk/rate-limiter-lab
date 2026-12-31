# 1. Algoritmalar

[README](../../README.md) · Sonraki: [HTTP ve katmanlar](02-http-and-layers.md)

Algoritmaların nasıl çalıştığını [yazı][yazi] anlatıyor. Bu sayfa koddaki karşılıklarını ve kodu okurken takılabileceğin
noktaları gösterir.

## Ortak arayüz

Beş algoritma ve iki Redis sürümü aynı arayüzü uygular
([`RateLimiter`](../../core/src/main/java/com/hikmetkutuk/ratelimiter/core/RateLimiter.java)):

```java
Decision tryAcquire(String key, int permits);
int evictIdle();
```

`key` kimin sayıldığını, `permits` isteğin kaç birim harcadığını söyler. Uygulama her istek için 1 birim harcar.
Limitten büyük bir `permits` hiçbir zaman karşılanamayacağı için `IllegalArgumentException` alır.

Dönen [`Decision`](../../core/src/main/java/com/hikmetkutuk/ratelimiter/core/Decision.java), HTTP header'larına
doğrudan çevrilir:

| Alan | Anlamı | Header |
|---|---|---|
| `limit` | Kota | `x-ratelimit-limit` |
| `remaining` | Bu istekten sonra kalan | `x-ratelimit-remaining` |
| `resetAt` | Kotanın **tamamen** dolduğu an | `x-ratelimit-reset` (epoch saniye) |
| `retryAfter` | Reddedilen isteğin geçebileceği en erken süre | `Retry-After` (saniye) |

Son iki alan aynı şeyi söylemez. Kapasitesi 5 olan ve saniyede 1 jeton dolan boş bir kovada `retryAfter` 1 saniye,
`resetAt` ise 5 saniye sonrasıdır (`BucketRateLimiterTest.tokenBucketAllowsBurstThenRefills`). Saniyeye çevirirken
ikisi de yukarı yuvarlanır. Aşağı yuvarlansaydı istemci erken gelir ve yeniden reddedilirdi.

## Pencere sınırında iki kat geçiş

Fixed window sayacı her pencerenin başında sıfırlar. Limit dakikada 10 iken istekler sınırın iki yanına yığılırsa
100 ms içinde 20 istek geçer:

```text
              pencere 1        |        pencere 2
 ------------------------------+------------------------------
              59,9 sn: 15 istek|60,0 sn: 15 istek
                      10 geçer |10 geçer
```

`RateLimiterContractTest.boundaryBurst` bu senaryoyu beş algoritmada çalıştırır. Fixed window 20, ötekiler 10 isteği
geçirir.

## Sliding window counter: 49,5 örneği

Bu algoritma önceki pencerenin sayacını, o pencerenin hâlâ kapsanan oranıyla çarpıp şimdiki sayaca ekler:

```text
tahmin = önceki × (1 − geçen / pencere) + şimdiki
geçer  ⇔ tahmin + permits ≤ limit
```

Yazıdaki örnekte limit 50, önceki pencerede 42 istek var ve yeni pencerenin %25'i geçti:

| İstek | Hesap | Sonuç |
|---|---|---|
| 18. | 42 × 0,75 + 18 = 49,5 | Geçer, `remaining` 0 |
| 19. | 42 × 0,75 + 19 = 50,5 | Reddedilir, `retryAfter` 715 ms |

715 ms, önceki pencerenin ağırlığının 19. isteğe yer açacak kadar düşmesi için gereken süredir.
`SlidingWindowCounterRateLimiterTest.articleExample` bu sayıları doğrular ve 715 ms sonra isteğin geçtiğini gösterir.

## Token bucket ve leaky bucket

Token bucket dolu başlar ve her istek jeton harcar. Leaky bucket'ın sayaç modelinde kova boş başlar, her istek su
ekler, taşıracak istek reddedilir. Biri kalan yeri, öteki dolu kısmı tutar. Kapasite ve hız aynıysa kararları da
aynıdır.

`BucketRateLimiterTest.leakyBucketMirrorsTokenBucket` ikisine aynı 10.000 rastgele isteği verir. `allowed` ve
`remaining` her istekte eşit çıkar. Süreler ise `double`'dan milisaniyeye yuvarlandığı için en çok 1 ms ayrılabilir.

Leaky bucket'ın kuyruk modeli farklıdır. İsteği reddetmez, bekletip sabit hızla işler. Bu repoda uygulanmadı.

## Eşzamanlılık

Durumu [`KeyedRateLimiter`](../../core/src/main/java/com/hikmetkutuk/ratelimiter/core/KeyedRateLimiter.java) anahtar
başına tutar ve `ConcurrentHashMap.compute` içinde günceller. Aynı anahtara gelen istekler sıraya girer.
`concurrentRequestsNeverExceedLimit` testinde 16 iş parçacığı 1.000'er istek gönderir ve limit 100 iken tam 100 istek
geçer.

Saat de `compute` içinde okunur. Dışarıda okunsaydı, pencere değişmeden hemen önce saati alan bir istek, yeni pencereyi
açan istekten sonra işlenebilirdi.

## Saat geri giderse

Sistem saati NTP düzeltmesiyle geri gidebilir. Algoritmalar bu durumda gördükleri en son zamanda bekler, harcanmış kota
geri gelmez (`clockSteppingBackGrantsNoExtraQuota`, `clockReturningAfterAStepBackGrantsNoExtraQuota`). Bunun bedeli
var: saat çok geri giderse kotası dolmuş bir anahtar, saat yetişene kadar kapalı kalır.

## Bellek temizliği

Her yeni IP ya da istemci bellekte bir kayıt açar. `evictIdle()` yalnızca durumu başlangıca dönmüş anahtarları siler:

| Algoritma | Silinebildiği an |
|---|---|
| Fixed window | Pencere bitince |
| Sliding window log | Son kayıt pencereden çıkınca |
| Sliding window counter | Pencere başlangıcından iki pencere sonra |
| Token bucket | Kova dolunca |
| Leaky bucket | Kova boşalınca |

Silinen anahtar geri geldiğinde aynı durumdan başlar, bu yüzden temizlik hiçbir kararı değiştirmez
(`evictionKeepsBehaviour`). Uygulama temizliği `ratelimit.eviction-interval` aralığıyla, varsayılan olarak dakikada bir
çalıştırır.

## Kendin dene

`scripts/demo.sh playground fixed-window` tek algoritmaya 12 istek gönderir. Limit 10 saniyede 5'tir ve sayaçlar her
zaman bellektedir. Bir çalıştırmada iki instance beşer istek geçirdi:

```text
 1  200  limit=5 remaining=4 retry-after=
 2  200  limit=5 remaining=4 retry-after=
 …
10  200  limit=5 remaining=0 retry-after=
11  429  limit=5 remaining=0 retry-after=5
12  429  limit=5 remaining=0 retry-after=5
```

Aynı `remaining` değerinin iki kez görünmesi, isteklerin iki ayrı sayaca gitmesindendir. Çalıştırma pencere sınırına
denk gelirse fixed window daha fazlasını geçirir.

[yazi]: https://hikmetkutuk.com/blog/rate-limiting-algoritmalari-ve-production-uygulamasi
