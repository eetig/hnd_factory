package org.example.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.example.entity.ElectricityActual;

/** 国网实际电费（2026-12-04） */
@Mapper
public interface ElectricityActualMapper extends BaseMapper<ElectricityActual> {
}
