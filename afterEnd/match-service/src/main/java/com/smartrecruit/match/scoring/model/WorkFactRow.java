package com.smartrecruit.match.scoring.model;

import lombok.Data;

/**
 * {@code resume_work_experience} 的一行（只取招呼语草稿用得上的三列）。
 *
 * <p>为什么不直接复用整表实体：草稿只需要"职位 / 公司 / 时间段"三个**事实**，
 * 把 description 也读进来只会让提示词里多出可以自由发挥的素材。
 */
@Data
public class WorkFactRow {

    private String companyName;

    private String position;

    private String duration;
}
