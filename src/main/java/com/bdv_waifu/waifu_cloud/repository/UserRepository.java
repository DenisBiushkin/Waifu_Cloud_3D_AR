package com.bdv_waifu.waifu_cloud.repository;

import com.bdv_waifu.waifu_cloud.entity.UserEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {
	Optional<UserEntity> findByIssuerAndSubject(String issuer, String subject);
}
