package com.smartrecruit.resume.util;

import lombok.extern.slf4j.Slf4j;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 从简历文件里提取纯文本，供 AI 解析使用。
 *
 * <p>支持 pdf / docx / doc / txt；<b>T84 起</b>另支持 jpg / jpeg / png（走 OCR），
 * 并给"扫描件 PDF（页面就是一张图、没有文本层）"补了 OCR 兜底。
 * 提取失败统一抛 IllegalStateException，由上层把解析状态置为失败（status=2）。
 *
 * <p><b>T84 的三条硬边界（不许后面被"图省事"改掉）</b>：
 * <ol>
 *   <li><b>只在"文本层抽取为空/过短"时才转 OCR</b> —— 绝不每个 PDF 都跑。
 *       OCR 要把每页渲染成 300 DPI 位图再识别，一份 5 页扫描件实测是秒级开销，
 *       对每个正常 PDF 都跑一遍纯属浪费（见 {@link #MIN_TEXT_CHARS} 的取值理由）。</li>
 *   <li><b>OCR 失败必须如实报</b>：语言包缺失 / 原生库加载失败 / 图片太糊，
 *       都要变成一句用户看得懂的 error_message，
 *       <b>绝不允许</b>"解析成功但内容为空"（那比报错更难发现）。</li>
 *   <li>图片格式（jpg/jpeg/png）没有文本层可言，直接走 OCR，不经过 PDFBox。</li>
 * </ol>
 */
@Slf4j
@Component
public class ResumeTextExtractor {

    /** AI 输入有长度成本，超长截断避免浪费 token（约 6 千字，足够一份简历） */
    private static final int MAX_CHARS = 6000;

    /**
     * PDF 文本层"够不够"的阈值：去空白后低于这个字数才转 OCR。
     *
     * <p><b>为什么是 50</b>：扫描件 PDF 的文本层通常是 0（纯图）或个位数
     * （水印 / 页眉 / 一个页码）；而一份哪怕很短的文本层简历也不会低于 50 字 ——
     * "姓名 + 手机 + 邮箱"就已经三十多字，再加一行经历就过了。
     * 取 50 是两头都留余量的折中：既能抓到"几乎没抽到东西"，
     * 又不至于把正常的短简历误判成扫描件（误判的代价只是慢一点，不是错，
     * 但没必要为此把阈值往上抬到几百，那会让"文本层只有页眉的扫描件"漏网）。
     */
    private static final int MIN_TEXT_CHARS = 50;

    /**
     * OCR 最多处理几页。
     *
     * <p>一份简历通常 1–3 页。上限取 5 是为了挡住"有人传一本 80 页的作品集扫描件" ——
     * 那种文件渲染 300 DPI 位图会直接把内存吃穿，而多出来的页对解析简历毫无价值。
     */
    private static final int OCR_MAX_PAGES = 5;

    /** OCR 渲染 DPI：300 是 Tesseract 对印刷体的推荐值；降到 150 中文识别率明显掉。 */
    private static final int OCR_DPI = 300;

    /**
     * OCR 被调用的次数（进程内累计）。
     *
     * <p><b>它存在的唯一理由是可证伪</b>：T84 的验收面有一条是"文本层 PDF 必须不走 OCR"，
     * 光靠人眼看日志不算数 —— 用这个计数可以在单元级断言"跑完一个文本层 PDF 后它没变"。
     */
    private static final AtomicLong OCR_INVOCATIONS = new AtomicLong();

    /** tessdata 目录。留空时用 {@link #DEFAULT_TESSDATA_HINTS} 里的候选路径探测。 */
    @Value("${resume.ocr.tessdata:}")
    private String tessdataDir;

    /** OCR 语言。中英混排：chi_sim 在前（简历以中文为主），eng 兜英文单词。 */
    @Value("${resume.ocr.lang:chi_sim+eng}")
    private String ocrLang;

    /** 本机实测的 Tesseract 安装位置（Windows），以及 Linux 的常见位置，仅作为兜底探测。 */
    private static final String[] DEFAULT_TESSDATA_HINTS = {
            "C:\\Program Files\\Tesseract-OCR\\tessdata",
            "C:\\Program Files (x86)\\Tesseract-OCR\\tessdata",
            "/usr/share/tesseract-ocr/4.00/tessdata",
            "/usr/share/tesseract-ocr/5/tessdata",
            "/usr/share/tessdata",
    };

    public String extract(Path file) {
        if (file == null || !Files.exists(file)) {
            throw new IllegalStateException("简历文件不存在: " + file);
        }

        String name = file.getFileName().toString().toLowerCase();
        String text;
        boolean usedOcr = false;
        try {
            if (name.endsWith(".pdf")) {
                text = extractPdf(file);
                // 边界 1：只有"文本层为空/过短"才转 OCR
                if (squeezedLength(text) < MIN_TEXT_CHARS) {
                    log.info("PDF 文本层仅 {} 字符（< {}），判定为扫描件，转 OCR：{}",
                            squeezedLength(text), MIN_TEXT_CHARS, file.getFileName());
                    text = ocrPdf(file);
                    usedOcr = true;
                } else {
                    log.info("PDF 文本层 {} 字符（≥ {}），走 PDFBox 原路径，未触发 OCR：{}",
                            squeezedLength(text), MIN_TEXT_CHARS, file.getFileName());
                }
            } else if (name.endsWith(".docx")) {
                text = extractDocx(file);
            } else if (name.endsWith(".doc")) {
                text = extractDoc(file);
            } else if (isImage(name)) {
                text = ocrImage(file);
                usedOcr = true;
            } else {
                text = Files.readString(file, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new IllegalStateException("简历文件读取失败: " + e.getMessage(), e);
        }

        text = normalize(text);
        if (text.isBlank()) {
            // 边界 2：OCR 过的还是空 → 必须是这句"图片太糊/扫描件识别不出"的明确报错，
            // 不能沿用普通 PDF 的那句（用户看到后会以为文件坏了，其实是要他换带文本层的 PDF）
            if (usedOcr) {
                throw new IllegalStateException(
                        "这是一份扫描件/图片，OCR 未能识别出有效文本，请上传带文本层的 PDF");
            }
            throw new IllegalStateException("简历内容为空，可能是扫描件或纯图片 PDF");
        }
        if (text.length() > MAX_CHARS) {
            log.info("简历文本过长（{} 字符），截断到 {}", text.length(), MAX_CHARS);
            text = text.substring(0, MAX_CHARS);
        }
        return text;
    }

    /** 供验收断言用：OCR 被真实调用了多少次。 */
    public static long getOcrInvocationCount() {
        return OCR_INVOCATIONS.get();
    }

    private static boolean isImage(String lowerName) {
        return lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png");
    }

    /** 去空白后的长度 —— 阈值判定必须用这个，否则一页全是空格的 PDF 会被当成"有内容"。 */
    private static int squeezedLength(String s) {
        return s == null ? 0 : s.replaceAll("\\s+", "").length();
    }

    // ==================== OCR ====================

    private String ocrPdf(Path file) throws IOException {
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            int pages = Math.min(doc.getNumberOfPages(), OCR_MAX_PAGES);
            if (doc.getNumberOfPages() > OCR_MAX_PAGES) {
                log.warn("扫描件 {} 共 {} 页，超过 OCR 上限 {} 页，只识别前 {} 页",
                        file.getFileName(), doc.getNumberOfPages(), OCR_MAX_PAGES, pages);
            }
            StringBuilder sb = new StringBuilder();
            PDFRenderer renderer = new PDFRenderer(doc);
            for (int i = 0; i < pages; i++) {
                BufferedImage img = renderer.renderImageWithDPI(i, OCR_DPI);
                sb.append(recognize(img)).append('\n');
            }
            return sb.toString();
        }
    }

    private String ocrImage(Path file) throws IOException {
        BufferedImage img = ImageIO.read(file.toFile());
        if (img == null) {
            throw new IllegalStateException(
                    "图片无法解码（文件可能已损坏，或不是真正的 jpg/png）：" + file.getFileName());
        }
        return recognize(img);
    }

    /**
     * 真正调一次 Tesseract。
     *
     * <p><b>为什么这里把 Error 也接住（本条是实测踩出来的，不是设计稿）</b>：
     * tessdata 指向空目录时，Tess4J 抛的不是 {@code TesseractException}，
     * 而是原生层直接 {@code throw new Error("Tesseract couldn't load any languages!")}。
     * 一开始只接 {@code TesseractException | UnsatisfiedLinkError | NoClassDefFoundError}，
     * 这个 Error 直接穿了出去 —— 全局处理器会把它翻成一句"服务器内部错误"，
     * 用户既不知道是语言包的事，也不知道该换带文本层的 PDF。这正是本单要防的那种失败。
     * 放它穿出去 = 判据 4 不合格，已修。
     *
     * <p>但 <b>OOM / StackOverflow / ThreadDeath 必须重抛</b>：
     * 把它们当成"OCR 不可用"吞掉，会让一次内存不足伪装成"用户文件的问题"，
     * 那是比报错更难排查的事故。
     */
    private String recognize(BufferedImage img) {
        OCR_INVOCATIONS.incrementAndGet();
        // Tess4J 5.x 的 Tesseract 没有 getDatapath()（编译期就报找不到符号），
        // 所以日志里用的是我们自己 resolve 出来的那个字符串，不回头去问 Tesseract 对象。
        String datapath = resolveTessdata();
        try {
            Tesseract tesseract = new Tesseract();
            tesseract.setDatapath(datapath);
            tesseract.setLanguage(ocrLang);
            log.info("OCR 开始：lang={}, tessdata={}, 图像 {}x{}",
                    ocrLang, datapath, img.getWidth(), img.getHeight());
            return tesseract.doOCR(img);
        } catch (Error e) {
            if (e instanceof VirtualMachineError || e instanceof ThreadDeath) {
                throw e;
            }
            throw ocrUnavailable(e);
        } catch (Exception e) {
            throw ocrUnavailable(e);
        }
    }

    private IllegalStateException ocrUnavailable(Throwable e) {
        String cause = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return new IllegalStateException(
                "OCR 引擎不可用，无法识别这份扫描件/图片简历（" + cause
                        + "）。请确认已安装 Tesseract 与 chi_sim 中文语言包（或检查 resume.ocr.tessdata 配置），"
                        + "或改上传带文本层的 PDF", e);
    }

    /**
     * 确定 tessdata 目录：配置优先 → 环境变量 → 本机候选路径 → 都没有就报明确错误。
     *
     * <p>刻意<b>不</b>静默回退到"当前工作目录下的 tessdata"：那种回退的结果是
     * Tesseract 抛一句"Error opening data file ... chi_sim.traineddata"，
     * 用户看不懂，排查要翻日志；这里提前判掉并给出可行动的一句话。
     */
    private String resolveTessdata() {
        if (tessdataDir != null && !tessdataDir.isBlank()) {
            return tessdataDir.trim();
        }
        String env = System.getenv("TESSDATA_PREFIX");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        for (String hint : DEFAULT_TESSDATA_HINTS) {
            if (Files.isDirectory(java.nio.file.Paths.get(hint))) {
                return hint;
            }
        }
        throw new IllegalStateException(
                "OCR 引擎不可用：找不到 tessdata 目录（已试配置项 resume.ocr.tessdata、"
                        + "环境变量 TESSDATA_PREFIX 与常见安装路径）。"
                        + "请安装 Tesseract 与 chi_sim 中文语言包，或通过 resume.ocr.tessdata 指定目录");
    }

    // ==================== 原有格式 ====================

    private String extractPdf(Path file) throws IOException {
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        }
    }

    private String extractDocx(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file);
             XWPFDocument doc = new XWPFDocument(in)) {
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph p : doc.getParagraphs()) {
                String t = p.getText();
                if (t != null && !t.isBlank()) {
                    sb.append(t).append('\n');
                }
            }
            // 表格里的文字也取出来，很多简历用表格排版
            doc.getTables().forEach(table ->
                    table.getRows().forEach(row ->
                            row.getTableCells().forEach(cell -> {
                                String t = cell.getText();
                                if (t != null && !t.isBlank()) {
                                    sb.append(t).append('\n');
                                }
                            })));
            return sb.toString();
        }
    }

    private String extractDoc(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file);
             HWPFDocument doc = new HWPFDocument(in);
             WordExtractor extractor = new WordExtractor(doc)) {
            StringBuilder sb = new StringBuilder();
            for (String p : extractor.getParagraphText()) {
                if (p != null && !p.isBlank()) {
                    sb.append(p).append('\n');
                }
            }
            return sb.toString();
        }
    }

    /** 压缩多余空白行，减少无意义 token */
    private String normalize(String text) {
        return text.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }
}
