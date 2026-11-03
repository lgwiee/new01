package com.smartrecruit.resume.support;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * T167 夹具读取器。
 *
 * <p>夹具是**纯文本正文**，不是真 PDF —— 结构门吃的是"提取之后的正文"，
 * 用 txt 直灌既能精确复现问题，也不必为验收准备二进制文件，
 * 更不会在验收过程中触发任何真实的解析/OCR/AI 调用。
 */
public final class T167Fixtures {

    /** 应通过：有工作经历的社招简历。 */
    public static final String REAL_RESUME = "real-resume-java-backend.txt";
    /** 应通过：没有工作经历的应届生简历（硬约束，不许误杀）。 */
    public static final String REAL_RESUME_FRESH = "real-resume-fresh-graduate.txt";
    /** 应拒绝：劳动合同。 */
    public static final String CONTRACT = "contract-labor.txt";
    /** 应拒绝：报价单。 */
    public static final String QUOTATION = "quotation-smt.txt";
    /** 应拒绝：论文。 */
    public static final String PAPER = "paper-thesis-abstract.txt";
    /** 应拒绝：只有手机号的便签。 */
    public static final String NOTE = "note-phone-only.txt";

    private T167Fixtures() {
    }

    public static String read(String name) {
        try (InputStream in = T167Fixtures.class.getResourceAsStream("/fixtures/t167/" + name)) {
            assertNotNull(in, "夹具缺失：/fixtures/t167/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("读取夹具失败：" + name, e);
        }
    }
}
