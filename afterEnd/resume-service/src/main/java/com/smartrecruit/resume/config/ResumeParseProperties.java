package com.smartrecruit.resume.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 简历解析的可调参数（T167）。
 *
 * <p>为什么单独一个类，而不是在 {@code ResumeParseServiceImpl} 里散着写
 * {@code @Value}：这三个值是"结构门"的**判据本身**，答辩时要能一句话说清
 * "门槛是多少、改哪里能调、默认为什么取这个数"。集中在一处，
 * 单测里也能直接 {@code new ResumeParseProperties()} 拿到与线上一致的默认值。
 *
 * <p><b>默认值都不是随便取的</b>（理由见各字段注释），且三项都可配 ——
 * 线上如果出现误杀，改 yaml 就能放宽，不用改代码重新打包。
 */
@Data
@Component
@ConfigurationProperties(prefix = "resume.parse")
public class ResumeParseProperties {

    /**
     * 正文（去空白后）的字数下限，默认 200。
     *
     * <p>取值理由：一页正常中文简历去空白后 300～800 字；合同/报价单正文通常 100～300 字；
     * 一条只有手机号的便签 20～50 字。200 落在"便签和短报价单"与"最简一页简历"之间。
     *
     * <p><b>这是四条里最可能误杀的一条</b>：一页极简的应届生简历（只有姓名+联系方式+
     * 教育背景两三行）可能压到 150 字左右。真被误杀时把它调小（例如 120）即可，
     * 或者让用户走「手动填写」——误杀时文案会明说"正文太短，当前 X 字，至少要 N 字"。
     */
    private int minChars = 200;

    /**
     * 必须命中的简历段落类别数，默认 3（共 6 类：教育 / 工作项目 / 技能 /
     * 求职意向 / 自我评价 / 证书奖项）。
     *
     * <p>取值理由：这是拦"合同 / 报价单 / 论文"的**主力条件**。它们可能命中"教育"或
     * "工作"一类，但极少同时出现"技能 + 求职意向 + 自我评价"这类求职专用段落。
     * 真简历（包括应届生）几乎必然命中 教育 + 技能 + 自我评价/求职意向。
     *
     * <p>调到 2 会把"只有教育+工作两段的老式简历"放进来；调到 4 会开始误杀
     * 没写自我评价的简历。默认 3 是两者的折中。
     */
    private int minSectionHits = 3;

    /** 结构门开关（{@code resume.parse.structure-gate.enabled}）。 */
    private StructureGate structureGate = new StructureGate();

    /**
     * 结构门开关。
     *
     * <p>默认 {@code true}（开着）。改成 {@code false} = 完全退回 T167 之前的行为
     * （只有"正文 20 字"和"模型结果全空"两道老门），用于线上真出误杀时的**紧急回滚**：
     * 改一行 yaml 重启即可，不用回滚代码。
     */
    @Data
    public static class StructureGate {
        private boolean enabled = true;
    }
}
