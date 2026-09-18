package com.smartrecruit.job.company;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简 Markdown 表格解析器 —— 只为解析 {@code tyc --md} 的输出而写。
 *
 * <p><b>为什么不引第三方库：</b>需求只要读两种固定形状的表
 * （{@code | 字段 | 值 |} 和 items 明细表），引一个通用 Markdown 解析器
 * 会把整个渲染模型拖进来，为一个 60 行的需求装几百 KB 的依赖不划算。
 *
 * <p><b>为什么不直接读 JSON：</b>CLI 默认输出 JSON，但实测中文字段在
 * Windows 控制台会按 GBK 解码成乱码（{@code chcp 65001} 也救不了）；
 * 而 {@code --output-file} 落盘的是纯 UTF-8。所以统一走"落盘 → 按 UTF-8 读"，
 * 再把 Markdown 表还原成 Map。这条路径是实测验证过的，不是猜测。
 */
public final class MarkdownTable {

    private MarkdownTable() {
    }

    /** 一个表格块。 */
    public static final class Block {
        private final List<String> headers;
        private final List<List<String>> rows;

        Block(List<String> headers, List<List<String>> rows) {
            this.headers = headers;
            this.rows = rows;
        }

        public List<String> getHeaders() {
            return headers;
        }

        public List<List<String>> getRows() {
            return rows;
        }

        /** 该表是否含有某一列（按表头名，忽略大小写与空白）。 */
        public boolean hasColumn(String column) {
            for (String header : headers) {
                if (header.equalsIgnoreCase(column)) {
                    return true;
                }
            }
            return false;
        }

        /** 把第 {@code index} 行转成 Map（表头 → 单元格）。 */
        public Map<String, String> rowAsMap(int index) {
            Map<String, String> map = new LinkedHashMap<>();
            List<String> row = rows.get(index);
            for (int i = 0; i < headers.size(); i++) {
                map.put(headers.get(i), i < row.size() ? row.get(i) : "");
            }
            return map;
        }

        /**
         * 两列表（{@code | 字段 | 值 |}）里按左列取值。
         *
         * @return 右列的值；找不到该行返回 null
         */
        public String valueOf(String key) {
            for (List<String> row : rows) {
                if (row.size() >= 2 && key.equals(row.get(0).trim())) {
                    return row.get(1).trim();
                }
            }
            return null;
        }
    }

    /** 解析出文本里全部表格块，按出现顺序返回。 */
    public static List<Block> parse(String markdown) {
        List<Block> blocks = new ArrayList<>();
        if (markdown == null || markdown.isBlank()) {
            return blocks;
        }
        String[] lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n");

        List<String> headers = null;
        List<List<String>> rows = new ArrayList<>();
        for (String raw : lines) {
            String line = raw.trim();
            boolean isTableRow = line.startsWith("|") && line.length() > 1;
            if (!isTableRow) {
                if (headers != null) {
                    blocks.add(new Block(headers, rows));
                    headers = null;
                    rows = new ArrayList<>();
                }
                continue;
            }
            List<String> cells = splitRow(line);
            if (isSeparator(cells)) {
                continue;
            }
            if (headers == null) {
                headers = cells;
            } else {
                rows.add(cells);
            }
        }
        if (headers != null) {
            blocks.add(new Block(headers, rows));
        }
        return blocks;
    }

    /** 在所有块里按左列名取值（两列表）。命中第一个即返回。 */
    public static String findTwoColumnValue(List<Block> blocks, String key) {
        for (Block block : blocks) {
            String value = block.valueOf(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** 找出第一个含指定列名的块。 */
    public static Block findBlockWithColumn(List<Block> blocks, String column) {
        for (Block block : blocks) {
            if (block.hasColumn(column)) {
                return block;
            }
        }
        return null;
    }

    /** 拆一行：去掉首尾竖线后按竖线切分。{@code \|} 视为字面竖线。 */
    private static List<String> splitRow(String line) {
        String body = line;
        if (body.startsWith("|")) {
            body = body.substring(1);
        }
        if (body.endsWith("|")) {
            body = body.substring(0, body.length() - 1);
        }
        String[] parts = body.replace("\\|", "\u0001").split("\\|", -1);
        List<String> cells = new ArrayList<>(parts.length);
        for (String part : parts) {
            cells.add(part.replace("\u0001", "|").trim());
        }
        return cells;
    }

    /** 分隔行：{@code |---|---|}，全部格子由 - 和 : 组成。 */
    private static boolean isSeparator(List<String> cells) {
        if (cells.isEmpty()) {
            return false;
        }
        for (String cell : cells) {
            if (cell.isEmpty()) {
                return false;
            }
            for (int i = 0; i < cell.length(); i++) {
                char c = cell.charAt(i);
                if (c != '-' && c != ':') {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 把 {@code key=value; key=value; …} 形式的单元格拆成 Map。
     *
     * <p>实测形状（登记信息里的 {@code sources} 行）：
     * {@code base=aboveScale=…; actualCapital=…; businessScope=…; name=慧博云通科技股份有限公司; …}
     *
     * <p><b>两个坑：</b>
     * <ol>
     *   <li>分隔符是<b>半角</b> {@code ;}，而 businessScope 值里用的是<b>全角</b> {@code ；}
     *       —— 所以按半角分号切是安全的，不会把经营范围拦腰砍断。</li>
     *   <li>{@code tags} 的值里<b>确实</b>有半角分号（{@code 存续;曾用名;A股…}），
     *       会被切碎成没有 {@code =} 的碎片。处理方式是：跳过所有不含 {@code =} 的碎片，
     *       并且用 putIfAbsent（先出现者为准）—— 免得后面的碎片覆盖掉真值。</li>
     * </ol>
     */
    public static Map<String, String> parseKeyValueCell(String cell) {
        Map<String, String> map = new LinkedHashMap<>();
        if (cell == null || cell.isBlank()) {
            return map;
        }
        for (String token : cell.split(";")) {
            String piece = token.trim();
            int eq = piece.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = piece.substring(0, eq).trim();
            // key 必须是纯标识符，否则说明这是被切碎的值片段（如 tags 的 "曾用名"）
            if (!key.matches("[A-Za-z][A-Za-z0-9]{0,40}")) {
                continue;
            }
            map.putIfAbsent(key, piece.substring(eq + 1).trim());
        }
        return map;
    }
}
