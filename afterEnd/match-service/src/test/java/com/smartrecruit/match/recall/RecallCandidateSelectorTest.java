package com.smartrecruit.match.recall;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 离线验证判据 C2 的<b>前提</b>：召回层不会漏掉 ground truth 里被标为"应推"的岗位。
 *
 * <p><b>不连数据库、不启 Spring 上下文</b>——纯布尔逻辑测试，任何时候都能跑，
 * 这也是它在"服务没起"时仍有价值的原因（真正出 recall@k 数字的那个
 * {@code RecallEvaluator} 需要 job-service + Nacos 在线）。
 *
 * <p>取<b>最坏情况</b>证明：把简历技能集和岗位技能集都置空
 * （此时唯一能保住岗位的信号只剩城市）。若这样召回仍保留<b>全部</b>应推岗位，
 * 那么带上真实技能数据后（技能交叠只会更强）更不可能被漏掉 ⇒ C2 前提成立。
 *
 * <p>注：当前 ground truth 是<b>单简历</b>（top-level {@code resume}），
 * 若后续扩到多简历，需按 cases[i].resumeId 分别取期望城市。
 */
class RecallCandidateSelectorTest {

    @Test
    void keepsAllRelevantJobs_worstCase_noSkillData() throws Exception {
        ClassPathResource res = new ClassPathResource("recall-ground-truth.json");
        assertTrue(res.exists(), "recall-ground-truth.json 缺失");

        String text;
        try (InputStream in = res.getInputStream()) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        JSONObject gt = JSON.parseObject(text);

        JSONArray cases = gt.getJSONArray("cases");
        assertFalse(cases == null || cases.isEmpty(), "cases 为空：ground truth 尚未盲标");

        // jobId → 岗位真实城市（盲标时逐条记在 detail 里）
        Map<Long, String> cityByJob = new HashMap<>();
        JSONArray detail = gt.getJSONArray("detail");
        if (detail != null) {
            for (int i = 0; i < detail.size(); i++) {
                JSONObject d = detail.getJSONObject(i);
                cityByJob.put(d.getLong("jobId"), d.getString("city"));
            }
        }

        String expectedCity = gt.getJSONObject("resume").getString("city");

        RecallCandidateSelector selector = new RecallCandidateSelector();
        int checked = 0;
        List<String> dropped = new ArrayList<>();

        for (int i = 0; i < cases.size(); i++) {
            JSONObject c = cases.getJSONObject(i);

            // 最坏情况：简历没有任何技能 ID
            ResumeProfile resume = new ResumeProfile();
            resume.setExpectedCity(expectedCity);

            List<Long> relevant = c.getJSONArray("relevantJobIds").toJavaList(Long.class);
            for (Long jobId : relevant) {
                JobProfile job = new JobProfile();
                job.setId(jobId);
                job.setCity(cityByJob.get(jobId));
                // 最坏情况：岗位技能集为空

                checked++;
                if (!selector.isCandidate(resume, job)) {
                    dropped.add(jobId + "(city=" + cityByJob.get(jobId) + ")");
                }
            }
        }

        assertTrue(checked > 0, "没有可检查的应推岗位");
        assertTrue(dropped.isEmpty(),
                "召回层在最坏情况（无技能数据）下丢掉了应推岗位：" + String.join(", ", dropped));

        System.out.println("[T87] 最坏情况召回保底：检查应推岗位 " + checked
                + " 个，全部保留 ✓（城市信号兜住，C2 前提成立）");
    }
}
