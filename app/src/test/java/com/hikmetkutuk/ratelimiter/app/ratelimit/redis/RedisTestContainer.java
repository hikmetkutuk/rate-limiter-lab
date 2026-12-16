package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One Redis container for the whole test run, started on first use; Testcontainers removes it when
 * the JVM exits. Same image as {@code compose.yaml}.
 */
public final class RedisTestContainer {

  private static final int REDIS_PORT = 6379;

  @SuppressWarnings("resource") // closed by the Testcontainers reaper at JVM exit
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.2-alpine"))
          .withExposedPorts(REDIS_PORT);

  static {
    REDIS.start();
  }

  private RedisTestContainer() {}

  /** Points Spring Boot at the container. */
  public static void register(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(REDIS_PORT));
  }

  /** A separate connection, like one application instance; the caller destroys it. */
  static LettuceConnectionFactory newConnection() {
    LettuceConnectionFactory factory =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(REDIS_PORT)));
    factory.afterPropertiesSet();
    factory.start();
    return factory;
  }

  /** Empties Redis; the template opens and closes the connection. */
  static void flushAll(StringRedisTemplate redis) {
    redis.execute(
        (RedisCallback<Void>)
            connection -> {
              connection.serverCommands().flushAll();
              return null;
            });
  }

  static StringRedisTemplate template(LettuceConnectionFactory connection) {
    StringRedisTemplate template = new StringRedisTemplate(connection);
    template.afterPropertiesSet();
    return template;
  }
}
