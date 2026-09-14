package com.smartrecruit.resume.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 从简历文件里提取纯文本，供 AI 解析使用。
 *
 * <p>支持 pdf / docx / doc / txt。提取失败统一抛 IllegalStateException，
 * 由上层把解析状态置为失败（status=2）。
 */
@Slf4j
@Component
public class ResumeTextExtractor {

    /** AI 输入有长度成本，超长截断避免浪费 token（约 6 千字，足够一份简历） */
    private static final int MAX_CHARS = 6000;

    public String extract(Path file) {
        if (file == null || !Files.exists(file)) {
            throw new IllegalStateException("简历文件不存在: " + file);
        }

        String name = file.getFileName().toString().toLowerCase();
        String text;
        try {
            if (name.endsWith(".pdf")) {
                text = extractPdf(file);
            } else if (name.endsWith(".docx")) {
                text = extractDocx(file);
            } else if (name.endsWith(".doc")) {
                text = extractDoc(file);
            } else {
                text = Files.readString(file, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new IllegalStateException("简历文件读取失败: " + e.getMessage(), e);
        }

        text = normalize(text);
        if (text.isBlank()) {
            throw new IllegalStateException("简历内容为空，可能是扫描件或纯图片 PDF");
        }
        if (text.length() > MAX_CHARS) {
            log.info("简历文本过长（{} 字符），截断到 {}", text.length(), MAX_CHARS);
            text = text.substring(0, MAX_CHARS);
        }
        return text;
    }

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
