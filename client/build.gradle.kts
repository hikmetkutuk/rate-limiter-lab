// Pure Java (java.net.http), no runtime dependencies: retrying client with backoff + jitter.
plugins {
    `java-library`
    application
    id("com.diffplug.spotless")
}

application {
    mainClass = "com.hikmetkutuk.ratelimiter.client.ClientDemo"
    // One line per log record, so the demo output reads like a transcript.
    applicationDefaultJvmArgs = listOf($$"-Djava.util.logging.SimpleFormatter.format=%4$s %5$s%n")
}
