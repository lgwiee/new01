package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.AnnouncementRequest;
import com.smartrecruit.match.dto.AnnouncementView;

import java.util.List;
import java.util.Map;

/**
 * 管理端公告发放（T193 §C）。
 *
 * <p><b>不做定时群发</b>：{@code sendNow=false} 只把公告存成 SCHEDULED，
 * 由管理员日后在后台点「立即发送」才展开成通知行。项目里没有任何调度器扫这张表。
 */
public interface AnnouncementService {

    /**
     * 只算接收人数，不写任何表。
     *
     * <p>前端在二次确认框里显示的就是这个数 —— 先问"要发给多少人"，
     * 用户确认后才调 {@link #create}，避免"点一下就全员收到"。
     */
    long preview(AnnouncementRequest request);

    /** 创建公告；sendNow=true 时同事务展开成 notification 行。 */
    AnnouncementView create(AnnouncementRequest request, Long adminId);

    /** 后台公告列表（新在前），带接收人数与实际落库行数。 */
    List<AnnouncementView> list();

    /** 把 SCHEDULED 的公告手动发出（唯一会触发发放的另一条路径）。 */
    AnnouncementView send(Long id, Long adminId);

    /** 撤回：只改 announcement.status，用户端读取侧随即不再显示。 */
    AnnouncementView revoke(Long id, Long adminId);

    /** 「指定用户」下拉的数据源（id / username / role）。 */
    List<Map<String, Object>> userOptions();
}
