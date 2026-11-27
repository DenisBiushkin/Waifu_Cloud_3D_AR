package com.bdv_waifu.waifu_cloud.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "app_users", uniqueConstraints = @UniqueConstraint(name = "uq_app_users_identity", columnNames = {"issuer", "subject"}))
public class UserEntity {

	@Id
	private UUID id;

	@Column(name = "issuer", nullable = false, length = 512)
	private String issuer;

	@Column(name = "subject", nullable = false)
	private String subject;

	@Column(name = "username", nullable = false)
	private String username;

	@Column(name = "display_name", nullable = false)
	private String displayName;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

}
