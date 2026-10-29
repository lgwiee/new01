package com.smartrecruit.job.platform;

import com.smartrecruit.job.dto.BossJobItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * T151 验收③之二：<b>{@code PlatformJobItem} 字段不丢</b>。
 *
 * <h3>为什么这条用例比"看起来"重要</h3>
 * 入库链路（判重、IngestGuard、字段截断、JD 取值、技能落库）仍然消费
 * {@link BossJobItem}，所以每一轮采集的数据都要经过
 * {@code BossJobItem → PlatformJobItem → BossJobItem} 这一趟。
 * <b>转换里漏一个字段不会报错</b>：那一列从此静默变 NULL，等到某天有人问
 * "为什么 {@code boss_active} 全是空"时，改动早已混在别的提交里。
 *
 * <p>所以这里用<b>反射</b>逐字段比对，而不是挑几个"关键字段"：
 * 挑字段等于把"哪些字段重要"钉死在用例里，而风险恰恰在不起眼的那个。
 */
class PlatformJobItemTest {

    @Test
    @DisplayName("P1 填满所有字段往返一趟：逐个字段相同（漏一个就红）")
    void roundTripKeepsEveryField() {
        BossJobItem original = fullyPopulated();
        BossJobItem back = PlatformJobItem.fromBossJobItem(original).toBossJobItem();

        for (Field field : BossJobItem.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            field.setAccessible(true);
            try {
                assertEquals(field.get(original), field.get(back),
                        "字段 " + field.getName() + " 在往返中丢了或被改了");
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    @DisplayName("P2 统一模型的字段都被赋值（不是写了字段却忘了映射）")
    void everyModelFieldIsMappedFromBossItem() {
        PlatformJobItem model = PlatformJobItem.fromBossJobItem(fullyPopulated());

        for (Field field : PlatformJobItem.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            field.setAccessible(true);
            try {
                Object value = field.get(model);
                // employerType / publishTime 是"所有平台都不返回"的两个字段（见字段注释），
                // 采集端不提供 ⇒ 这里恒为 null，属于设计而非遗漏。
                if ("employerType".equals(field.getName()) || "publishTime".equals(field.getName())) {
                    assertNull(value, field.getName() + " 当前不该有值（采集端不返回）");
                    continue;
                }
                assertNotNull(value, "字段 " + field.getName() + " 没有被映射（漏字段）");
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    @DisplayName("P3 null 安全：空 item 往返不抛异常，字段仍为空")
    void handlesNullAndEmptyGracefully() {
        assertNull(PlatformJobItem.fromBossJobItem(null));

        BossJobItem empty = new BossJobItem();
        BossJobItem back = PlatformJobItem.fromBossJobItem(empty).toBossJobItem();
        assertNull(back.getJobId());
        assertNull(back.getTitle());
        assertNull(back.getDescription());
    }

    @Test
    @DisplayName("P4 列表字段做的是拷贝，不是共享引用（改一边不该动另一边）")
    void listFieldsAreCopied() {
        BossJobItem original = fullyPopulated();
        PlatformJobItem model = PlatformJobItem.fromBossJobItem(original);

        model.getSkills().add("不会出现在原对象里");
        assertEquals(2, original.getSkills().size(), "模型里的列表应当是拷贝，不该改到采集端对象");
    }

    /** 一条"每个字段都有值"的样本：空字段测不出丢字段。 */
    private static BossJobItem fullyPopulated() {
        BossJobItem item = new BossJobItem();
        item.setJobId("t151-roundtrip-1");
        item.setSourceUrl("https://www.zhipin.com/job_detail/t151-roundtrip-1.html");
        item.setTitle("Java开发工程师");
        item.setCompany("某某科技");
        item.setSalary("15-25K·14薪");
        item.setCity("长沙");
        item.setDistrict("岳麓区");
        item.setExperience("3-5年");
        item.setEducation("本科");
        item.setSkills(List.of("Java", "Spring Boot"));
        item.setWelfare(List.of("五险一金", "年终奖"));
        item.setIndustry("互联网");
        item.setScale("100-499人");
        item.setStage("B轮");
        item.setBossName("张先生");
        item.setBossTitle("技术总监");
        item.setBossActive("今日活跃");
        item.setSecurityId("sec-t151-roundtrip");
        item.setGreeted(Boolean.FALSE);
        item.setSource("boss");
        item.setRawText("{\"jd\":\"原始 JSON\"}");
        item.setDescription("岗位职责：负责后端服务设计与开发；任职要求：熟悉 Java、Spring Boot、MySQL。");
        return item;
    }
}
