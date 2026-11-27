package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.domain.GenerationJobDomain;
import com.bdv_waifu.waifu_cloud.domain.Quality;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

@Mapper(config = MappingConfig.class)
public interface JobMapper {
	@Mapping(target = "quality", qualifiedByName = "storedToQuality")
	GenerationJobDomain toDomain(GenerationJobEntity entity);

	@Mapping(target = "quality", qualifiedByName = "qualityToStored")
	GenerationJobEntity toEntity(GenerationJobDomain domain);

	@Named("storedToQuality")
	default Quality storedToQuality(String stored) {
		return stored == null ? null : Quality.from(stored);
	}

	@Named("qualityToStored")
	default String qualityToStored(Quality quality) {
		return quality == null ? null : quality.stored();
	}
}
