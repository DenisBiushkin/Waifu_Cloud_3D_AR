package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.domain.UserDomain;
import com.bdv_waifu.waifu_cloud.repository.UserRepository;
import com.bdv_waifu.waifu_cloud.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class UserIdentityTests {
	@Autowired UserService users;
	@Autowired UserRepository repository;

	@Test void concurrentFirstRequestsResolveToOnePersistentOwner() throws Exception {
		String subject = UUID.randomUUID().toString();
		String issuer = "http://localhost:8180/realms/waifu";
		var start = new CountDownLatch(1);
		try (var pool = Executors.newFixedThreadPool(4)) {
			List<Future<UUID>> results = new ArrayList<>();
			for (int i = 0; i < 4; i++) results.add(pool.submit(() -> {
				start.await();
				return users.resolve(new UserDomain(UUID.randomUUID(), issuer, subject, "owner", "Owner", Instant.now())).id();
			}));
			start.countDown();
			Set<UUID> ids = new HashSet<>();
			for (var result : results) ids.add(result.get(15, TimeUnit.SECONDS));
			assertEquals(1, ids.size());
			assertEquals(ids.iterator().next(), repository.findByIssuerAndSubject(issuer, subject).orElseThrow().getId());
		}
	}
}
