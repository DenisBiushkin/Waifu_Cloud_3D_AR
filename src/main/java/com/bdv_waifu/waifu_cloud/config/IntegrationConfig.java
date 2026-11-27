package com.bdv_waifu.waifu_cloud.config;

import io.minio.MinioClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({KeycloakProperties.class, BackendProperties.class, MinioProperties.class,
	FiguresProperties.class, JobsProperties.class})
public class IntegrationConfig {
	@Bean
	MinioClient minioClient(MinioProperties properties) {
		return MinioClient.builder().endpoint(properties.endpoint().toString())
			.credentials(properties.accessKey(), properties.secretKey()).region(properties.region()).build();
	}
}
