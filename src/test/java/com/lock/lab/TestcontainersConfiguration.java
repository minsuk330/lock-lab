package com.lock.lab;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	MySQLContainer mysqlContainer() {
		// 재현성을 위해 부동 태그(latest) 대신 버전 고정.
		// max_connections 상향 — Hikari 풀(100)이 커넥션을 확보할 수 있도록(기본 151).
		return new MySQLContainer(DockerImageName.parse("mysql:8.0.40"))
				.withCommand("--max-connections=300");
	}

}
