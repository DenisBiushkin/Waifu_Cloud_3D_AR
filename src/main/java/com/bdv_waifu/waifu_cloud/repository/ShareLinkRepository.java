package com.bdv_waifu.waifu_cloud.repository;

import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ShareLinkRepository extends JpaRepository<ShareLinkEntity, UUID> {
	Optional<ShareLinkEntity> findFirstByFigureId(UUID figureId);
	List<ShareLinkEntity> findAllByFigureIdIn(Collection<UUID> figureIds);
	Optional<ShareLinkEntity> findByToken(String token);
}
