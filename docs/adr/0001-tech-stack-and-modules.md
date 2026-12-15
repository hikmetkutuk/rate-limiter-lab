# ADR-0001: Teknik yığın ve modül yapısı

## Durum
Kabul edildi (2026-12-15). Sürümler 2026-12-15'te doğrulandı.

## Bağlam
`rate-limiter-lab`, "Rate Limiting: Algoritmalar, Trade-off'lar ve Production'da Uygulama" yazısının
çalışan örneğidir. Okur yazıdaki her kavramı kodda bulabilmelidir. Bu yüzden okunabilirlik, kütüphane
kolaylığından önce gelir.

İlk sürüm kapsamı şunları gerektirir:
- Beş algoritma (fixed window, sliding window log, sliding window counter, token bucket, leaky bucket
  sayaç modeli), ortak bir arayüzle.
- HTTP katmanı: katmanlı limit (IP, API key, endpoint), `x-ratelimit-*` header'ları, 429 + `Retry-After`.
- Dağıtık sürüm: token bucket ve sliding window counter için Redis + atomik Lua.
- Karşılaştırma: Nginx arkasında 2 instance ile bellek içi ve Redis modları.
- Bellek içi anahtar temizliği, Micrometer metrikleri.
- İstemci tarafı: exponential backoff + full jitter.

Kısıtlar: makinede Java 25, Gradle ve Docker var, Maven yok. Okur yalnızca Docker ve bir JDK ile
projeyi çalıştırabilmelidir.

## Karar

### Dil ve derleme
- Java 25 (LTS), Gradle toolchain ile sabitlenir. `record` ve `sealed` gibi yeni dil özellikleri
  yalnızca doğal uyduğu yerde kullanılır, sırf göstermek için eklenmez.
- Gradle Kotlin DSL ve Gradle wrapper. Ortak ayarlar (toolchain, test, Spotless) kök build
  dosyasındadır, `buildSrc` kullanılmaz.
- Gradle wrapper 9.9.4 (dağıtım checksum'ı `gradle-wrapper.properties`'te).
- Spring Boot 4.2.0. Test kütüphaneleri dahil bağımlılık sürümleri Boot BOM'undan gelir. `core` ve
  `client` BOM'u yalnızca test bağımlılıkları için kullanır, çalışma zamanında bağımlılıksız kalır.

### Modüller

```
rate-limiter-lab/
├─ core/     saf Java, bağımlılıksız: RateLimiter arayüzü, 5 algoritma, Clock, evictIdle()
├─ app/      Spring Boot: filtre + katmanlar, header/429, Redis + Lua limiter'ları, metrikler, demo API
├─ client/   saf Java (java.net.http): backoff + full jitter istemcisi
├─ docker/   nginx.conf
└─ compose.yaml
```

```mermaid
graph TD
    Client["client<br/>(backoff + jitter)"] --> Nginx["Nginx"]
    Nginx --> App1["app #1"]
    Nginx --> App2["app #2"]
    App1 --> Core["core<br/>(5 algoritma, bellek içi)"]
    App2 --> Core
    App1 --> Redis[("Redis<br/>Lua script'leri")]
    App2 --> Redis
```

- `core` Spring'e ve hiçbir kütüphaneye bağımlı değildir. Algoritmalar framework'süz okunur ve
  başka projeye kopyalanabilir.
- Arayüz `tryAcquire(key, permits)` biçimindedir. İlk sürümde `permits = 1`, kaynak bazlı limit
  sonradan eklenebilir.
- Redis limiter'ları `app` içindedir. Yalnızca iki algoritma için ayrı modül gereksiz bir katman olur.
- `client` sunucu kodundan ayrıdır, böylece yazının istemci bölümü tek yerde bulunur.

### Algoritmalar
Beş algoritmayı da sıfırdan yazıyoruz. Bucket4j ve Resilience4j'yi kullanmıyoruz, README'deki
"production'da ne kullanılır" bölümünde anıyoruz.

### Redis
- Spring Data Redis + Lettuce (Boot varsayılanı). Script'ler `RedisScript` ile çalışır (EVALSHA).
- Lua script'leri ayrı dosyalardadır: `app/src/main/resources/scripts/*.lua`.
- Zaman kaynağı: `core`'da enjekte edilen `Clock`, Redis sürümünde Lua içinde `redis.call('TIME')`.
  Uygulama instance'larının saati kullanılmaz.
- Redis imajı compose'da ve Testcontainers'ta sürüme sabitlenir: `redis:8.12.2-alpine`. Redis 8'in
  lisansı RSALv2 / SSPLv1 / AGPLv3'tür. BSD lisanslı Valkey de aynı script'lerle çalışır.

### Anahtar temizliği
Durum `ConcurrentHashMap`'te son erişim zamanıyla tutulur. `core`'daki `evictIdle()` yalnızca
durumu "sıfırlanmış" anahtarları siler (penceresi geçmiş ya da bucket'ı dolu). Silinen anahtar yeniden
oluştuğunda aynı durumdan başladığı için doğruluk bozulmaz. `app` bunu `@Scheduled` ile çağırır ve
silinen sayısını Micrometer'a yazar.

### Test ve kod biçimi
- JUnit 5 + AssertJ her modülde.
- `core`: elle ilerletilen test saati, `Thread.sleep` yok.
- `app`: Redis testleri Testcontainers ile gerçek Redis'e karşı.
- `client`: JDK `HttpServer` ile sahte sunucu.
- Spotless 8.12.0 + google-java-format 2.0.0 (Java 25 için en az 1.30.0 gerekir). PMD / Checkstyle yok.

## Sonuçlar

### Olumlu
- Algoritmalar kütüphane arkasında kaybolmaz, yazıyla kod satır satır eşleşir.
- `core` testleri hızlı ve deterministiktir.
- Redis'te tek zaman kaynağı, instance'lar arası saat kaymasını ortadan kaldırır.
- Okur için kurulum: JDK + Docker. Gradle wrapper gerisini halleder.

### Olumsuz
- Beş algoritma ve iki Lua script'inin bakımı bize kalır. Kütüphanelerin test edilmiş kenar
  durumlarından yararlanılmaz.
- Redis testleri gerçek zamana bağlıdır, çünkü Lua `TIME` kullanır. Bu testler kısa pencerelerle
  yazılmalıdır ve zamanlamaya duyarlı olabilir.
- Testcontainers, testler için Docker gerektirir.
- Üç modül, tek modüle göre daha fazla build dosyası demektir.

### Nötr
- Maven'a alışkın okurlar için README komutları Gradle'a göre yazılır.

## Değerlendirilen seçenekler
- **Bucket4j / Resilience4j:** Yalnızca token bucket ailesini kapsar, öğretilecek mantığı gizler.
  README notu olarak kaldı.
- **Bucket4j ile yan yana karşılaştırma:** Öğretici ama bağımlılık ve bakım yükü ekler.
- **Maven:** Okura tanıdık, ama makinede yok ve çok modülde daha fazla tekrar üretir.
- **Gradle Groovy DSL:** Daha çok örnek var, ama tip denetimi ve IDE desteği zayıf.
- **Tek modül, paketlerle ayrım:** En sade, ama `core`'un Spring'den bağımsızlığını derleyici
  garanti etmez.
- **Ayrı `redis` modülü:** İki algoritma için gereksiz katman.
- **Ham Lettuce / Jedis:** Daha fazla bağlantı kodu, rehbere katkısı yok.
- **Zamanı uygulamadan Lua'ya geçirmek:** Testte kontrol edilebilir, ama instance saat kaymasına açık.
- **Caffeine ile temizlik:** `core`'a bağımlılık ekler, "ne zaman silmek güvenli" sorusunu gizler.
- **WireMock:** `client` için gereksiz bağımlılık. JDK `HttpServer` yeterli.

## Riskler
- Sürümler hızlı eskir. Yükseltmeler bu ADR'yi değil `build.gradle.kts`'i günceller.
- Testcontainers CI'da (GitHub Actions `ubuntu-latest`) Docker gerektirir. Runner'da Docker hazır gelir.

## Kaynaklar
- Kaynak yazı: https://hikmetkutuk.com/blog/rate-limiting-algoritmalari-ve-production-uygulamasi
- Spring Boot sistem gereksinimleri: https://docs.spring.io/spring-boot/system-requirements.html
- Gradle uyumluluk tablosu: https://docs.gradle.org/current/userguide/compatibility.html
