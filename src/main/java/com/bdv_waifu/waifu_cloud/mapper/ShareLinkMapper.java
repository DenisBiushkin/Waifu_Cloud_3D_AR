package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.domain.ShareLinkDomain;
import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import org.mapstruct.Mapper;

@Mapper(config = MappingConfig.class)
public interface ShareLinkMapper {
	ShareLinkDomain toDomain(ShareLinkEntity entity);
	ShareLinkEntity toEntity(ShareLinkDomain domain);
}
