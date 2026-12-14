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
@Table(name = "share_links", uniqueConstraints = @UniqueConstraint(name = "uq_share_links_token", columnNames = "token"))
public class ShareLinkEntity {

	@Id
	private UUID id;

	@Column(name = "figure_id", nullable = false)
	private UUID figureId;

	@Column(name = "token", nullable = false, length = 64)
	private String token;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@PrePersist
	void onCreate() { if (createdAt == null) createdAt = Instant.now(); }
}
