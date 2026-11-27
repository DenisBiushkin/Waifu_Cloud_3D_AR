package com.bdv_waifu.waifu_cloud.repository;

import com.bdv_waifu.waifu_cloud.entity.FigurePhotoEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FigurePhotoRepository extends JpaRepository<FigurePhotoEntity, UUID> {
	List<FigurePhotoEntity> findByFigureIdOrderByOrdinalAsc(UUID figureId);
	List<FigurePhotoEntity> findAllByFigureIdIn(Collection<UUID> figureIds);
	Optional<FigurePhotoEntity> findByFigureIdAndOrdinal(UUID figureId, int ordinal);
}
