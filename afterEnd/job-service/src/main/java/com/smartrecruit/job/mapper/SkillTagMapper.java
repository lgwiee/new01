package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.SkillTag;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SkillTagMapper extends BaseMapper<SkillTag> {

    /**
     * 按技能标签 ID 批量取标签名，供 JobServiceImpl.getJobDetail 展示岗位技能。
     *
     * <p>与 JobSkillMapper.selectSkillIdsByJobId 同因：原先只有声明没有实现，
     * 调用即报 "Invalid bound statement (not found)"。
     *
     * <p>调用方已用 skillIds.isEmpty() 做过空集合短路，这里仍用 &lt;script&gt;
     * 包一层 foreach，避免空集合拼出非法 SQL。
     */
    @Select("<script>"
            + "SELECT tag_name FROM skill_tag WHERE id IN "
            + "<foreach item='id' collection='ids' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<String> selectTagNamesByIds(@Param("ids") List<Long> ids);
}