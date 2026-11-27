package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.domain.FigureDomain;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import org.mapstruct.Mapper;

@Mapper(config = MappingConfig.class)
public interface FigureMapper {
	FigureDomain toDomain(FigureEntity entity);
	FigureEntity toEntity(FigureDomain domain);
}
