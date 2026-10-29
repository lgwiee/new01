package com.smartrecruit.job.platform;

import com.smartrecruit.job.dto.IngestRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * T151：{@link SearchCommand} 与 {@link IngestRequest} 的<b>互转不丢字段</b>。
 *
 * <h3>为什么这条用例值得单独写</h3>
 * {@code SearchCommand} 是"scraper 只看得到这些参数"的声明，而真正发给采集端的
 * 仍然是 {@code IngestRequest}。两者之间多了一层拷贝，风险就是<b>漏抄一个字段</b>：
 * 最典型的 {@code withDetail} —— 漏了它，"带 JD 采集"会静默失效，
 * 不报错、日志看起来一切正常，只是 {@code jd_text} 从此都为空。
 *
 * <p>所以这里用反射把两个类的同名字段逐个比一遍，并且<b>断言字段集合本身不能漂</b>。
 */
class SearchCommandTest {

    @Test
    @DisplayName("S1 IngestRequest → SearchCommand → IngestRequest：同名字段全等")
    void roundTripKeepsEverySearchField() {
        IngestRequest original = fullyPopulated();
        IngestRequest back = SearchCommand.from(original).toIngestRequest();

        for (Field field : IngestRequest.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            String name = field.getName();
            if ("rawText".equals(name)) {
                // 导入模式的粘贴文本不属于"搜索参数"，SearchCommand 刻意不带它
                // （scraper 不该知道调用方是粘贴导入还是采集）。
                continue;
            }
            field.setAccessible(true);
            try {
                assertEquals(field.get(original), field.get(back), "字段 " + name + " 在互转中丢了");
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    @DisplayName("S2 入参为 null 时按默认平台处理（T23 之前的兼容口径）")
    void nullRequestFallsBackToDefaultPlatform() {
        SearchCommand cmd = SearchCommand.from(null);
        assertEquals(Platforms.DEFAULT, cmd.getPlatform());
        assertNull(cmd.getQuery());
    }

    @Test
    @DisplayName("S3 带 JD 采集开关必须原样传下去（漏了它 = 静默不补正文）")
    void withDetailIsCarried() {
        IngestRequest request = new IngestRequest();
        request.setWithDetail(Boolean.TRUE);
        request.setDetailDelayMin(15.0);
        request.setDetailDelayMax(25.0);

        IngestRequest back = SearchCommand.from(request).toIngestRequest();
        assertEquals(Boolean.TRUE, back.getWithDetail());
        assertEquals(15.0, back.getDetailDelayMin());
        assertEquals(25.0, back.getDetailDelayMax());
    }

    @Test
    @DisplayName("S4 默认值来自 IngestRequest 自身的字段初始化，不是在这里另抄一份")
    void defaultsComeFromIngestRequest() {
        SearchCommand cmd = SearchCommand.from(new IngestRequest());
        assertEquals(1, cmd.getPages());
        assertEquals(15, cmd.getCount());
        assertEquals(3.0, cmd.getDelayMin());
        assertEquals(5.0, cmd.getDelayMax());
        assertNotNull(cmd.getPlatform());
    }

    private static IngestRequest fullyPopulated() {
        IngestRequest request = new IngestRequest();
        request.setQuery("Java开发");
        request.setCity("长沙");
        request.setSalary("10-20K");
        request.setExperience("3-5年");
        request.setEducation("本科");
        request.setPages(3);
        request.setCount(40);
        request.setDelayMin(3.5);
        request.setDelayMax(6.5);
        request.setWithDetail(Boolean.TRUE);
        request.setDetailDelayMin(15.0);
        request.setDetailDelayMax(25.0);
        request.setPlatform("liepin");
        request.setSource("liepin");
        return request;
    }
}
