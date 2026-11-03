package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import org.apache.ibatis.io.Resources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * T163（五）：{@code security_id} 的<b>读写可见性</b> —— 单条能取到、列表不带上。
 *
 * <h3>为什么这两条要用"结构断言"而不是跑 SQL</h3>
 * 它们约束的不是某一条 SQL 的结果，而是<b>两处列清单的来源</b>：
 * <ul>
 *   <li>按 id 取单条走 MyBatis-Plus 的 {@code selectById}，它的列清单由
 *       {@link Job} 上的 {@code @TableField} 生成 —— 所以"实体里有这个字段且 {@code exist != false}"
 *       就等于"单条查询会带它"；</li>
 *   <li>列表查询走 {@code JobMapper.xml} 的 {@code jobListColumns}，
 *       那是<b>手写白名单</b> —— 只要它没写 security_id，列表就不会多传这 200 字符。</li>
 * </ul>
 * 前一版实现里这两件事都容易"顺手改错"：把字段标成 {@code exist = false}（单条查不到，
 * 而补 JD 需要它），或者图省事把它加进 jobListColumns（一页 20 条白传 4KB）。
 * 这条用例把两个方向都钉住 —— 后者尤其重要，它是 T91/T92 的瘦身口径。
 */
class JobSecurityIdMappingT163Test {

    @Test
    @DisplayName("M1 实体声明：securityId 映射到 security_id 且参与持久化（单条查询才带得出来）")
    void entityMapsSecurityIdAsPersistentColumn() throws Exception {
        Field field = Job.class.getDeclaredField("securityId");
        TableField annotation = field.getAnnotation(TableField.class);
        assertNotNull(annotation, "必须显式写 @TableField(\"security_id\")，否则列名会按驼峰猜");
        assertTrue("security_id".equals(annotation.value()), "列名必须是 security_id");
        assertFalse(annotation.exist() == false,
                "不能是 exist=false：那样 selectById 就不会带这一列，补 JD 永远拿到 null");
    }

    @Test
    @DisplayName("M2 jobListColumns 不含 security_id（列表瘦身口径，T91/T92）")
    void listColumnsStaySlim() throws Exception {
        String xml;
        try (InputStream in = Resources.getResourceAsStream("mapper/JobMapper.xml")) {
            assertNotNull(in, "找不到 mapper/JobMapper.xml");
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int start = xml.indexOf("<sql id=\"jobListColumns\">");
        assertTrue(start >= 0, "jobListColumns 不见了？列表的列清单是它说了算");
        int end = xml.indexOf("</sql>", start);
        String block = xml.substring(start, end);

        assertFalse(block.contains("security_id"),
                "列表不该带 security_id：它不是展示字段，一页 20 条白传 4KB（T91/T92 瘦身口径）");
    }
}
