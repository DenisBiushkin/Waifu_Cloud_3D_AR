package com.bdv_waifu.waifu_cloud.entity;

import com.bdv_waifu.waifu_cloud.domain.JobStatus;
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
@Table(name = "generation_jobs")
public class GenerationJobEntity {

	@Id
	private UUID id;

	@Column(name = "figure_id", nullable = false)
	private UUID figureId;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 16)
	private JobStatus status;

	/** Lowercase quality preset name (auto/fast/standard/high/max); the worker picks the resolution. */
	@Column(name = "quality", nullable = false, length = 16)
	private String quality = "auto";

	@Column(name = "attempt", nullable = false)
	private int attempt;

	@Column(name = "max_attempts", nullable = false)
	private int maxAttempts;

	@Column(name = "lease_token")
	private UUID leaseToken;

	@Column(name = "lease_expires_at")
	private Instant leaseExpiresAt;

	@Column(name = "heartbeat_at")
	private Instant heartbeatAt;

	@Column(name = "error_message")
	private String errorMessage;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@PrePersist
	void onCreate() {
		Instant now = Instant.now();
		if (createdAt == null) createdAt = now;
		if (updatedAt == null) updatedAt = now;
		if (quality == null) quality = "auto";
	}

	@PreUpdate
	void onUpdate() { updatedAt = Instant.now(); }
}
