package com.bdv_waifu.waifu_cloud.repository;

import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FigureRepository extends JpaRepository<FigureEntity, UUID> {
	List<FigureEntity> findByUserIdOrderByCreatedAtDesc(UUID userId);
	Optional<FigureEntity> findByIdAndUserId(UUID id, UUID userId);
}
