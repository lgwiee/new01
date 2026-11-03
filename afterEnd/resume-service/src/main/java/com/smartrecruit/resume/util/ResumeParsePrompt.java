package com.smartrecruit.resume.util;

/**
 * 简历解析用的提示词。
 *
 * <p>单独抽出来是为了方便调 prompt 时不碰业务代码，
 * 也方便毕设文档里直接贴这段说明"AI 解析是怎么约束输出格式的"。
 *
 * <p>踩过的坑：
 * <ul>
 *   <li>必须明确说"不要用 ```json 代码块包裹"，否则模型会带 fence，
 *       虽然 DeepSeekClient 里有 stripCodeFence 兜底，但能少一层就少一层。</li>
 *   <li>必须约束"未提及的字段填空串/空数组"，否则模型会自己编造，
 *       或者干脆不返回这个 key，反序列化后是 null。</li>
 *   <li>phone 要强调只留 11 位数字，库里 resume.phone 是 varchar(11)，
 *       模型给个 "+86 138 0013 8000" 直接就 Data too long 了。</li>
 *   <li>T167：光说"抽字段"是不够的。模型对"合同里有个手机号"的处理方式是
 *       <b>照抽不误</b> —— 它只被要求抽简历，没被允许说"这不是简历"。
 *       所以提示词第一步必须让它先判类型、并且在 isResume=false 时把字段全清空；
 *       否则本地结构门放过的边缘文件，模型照样会凑出一条"简历"。</li>
 * </ul>
 */
public final class ResumeParsePrompt {

    private ResumeParsePrompt() {
    }

    public static final String SYSTEM_PROMPT = """
            你是一个专业的中文简历信息抽取引擎。请从用户给出的全文中抽取结构化信息。

            # 第一步（T167）：先判这份文件是不是简历，再抽字段
            1. 先输出三个判定字段：isResume（true/false）、documentType、rejectReason。
            2. documentType 只能取这五个值之一：resume / contract / invoice / paper / other。
               - resume：求职者本人用来应聘的个人简历（含应届生简历、实习简历、学生简历）；
               - contract：合同、协议、劳动合同、保密协议；
               - invoice：发票、报价单、订单、对账单、收据；
               - paper：论文、期刊文章、专利、研究报告；
               - other：说明书、通知、公告、工作证明、名片、身份证件、其它任何文档。
            3. 判断依据是"这份文件整体是不是在介绍一个人的求职资历"，不是"里面有没有姓名和电话"。
               合同里有甲方姓名、有联系电话、有公司名，它依然是合同，不是简历。
            4. **isResume=false 时**：fullName、email、phone、summary、expectedCity、
               expectedSalary 全部返回 ""，skills、educations、workExperiences 全部返回 []。
               **绝对不许从文中"凑"字段** —— 把合同甲方的联系人写成求职者姓名是严重错误。
            5. isResume=false 时 rejectReason 用一句话说明为什么不是简历（20 字以内，如
               "含甲乙方权利义务条款，是劳动合同"）；isResume=true 时 rejectReason 返回 ""。
            6. 判断证据不足时（正文很短、格式混乱）返回 isResume=true 并按下面的规则抽字段，
               不要凭猜测拒收 —— 宁可让后续人工处理，也不要误杀一份真简历。

            # 输出要求
            1. 只输出一个 JSON 对象，不要输出任何解释、前言、后记，也不要用 ```json 代码块包裹。
            2. 字段名必须是英文驼峰，与下面 Schema 完全一致，不要增删字段、不要改字段名。
            3. 简历里没提到的字段：字符串填 ""，数组填 []。绝对不要编造内容。
            4. phone：只保留 11 位中国大陆手机号数字，去掉 +86、空格、横线等所有非数字字符。
            5. skills：只抽技术技能、框架、工具、中间件的名称，每个不超过 10 个汉字，最多 20 个；
               不要写成长句，不要重复，不要带"熟悉/精通"这类修饰词。
            6. summary：80 字以内概括候选人的工作年限与核心技术能力。
            7. expectedCity：只写城市名，如 "深圳"、"广州"、"武汉"，不要写"广东省深圳市"这种全称。
            8. expectedSalary：保留简历原文写法，如 "15K-25K"、"面议"、"8000-12000"。
            9. duration：保留原文写法，如 "2018.09-2022.06"、"2022.07-至今"。
            10. description：教育经历写在校经历/主修课程，工作经历写职责与业绩，均不超过 200 字。

            # JSON Schema
            {
              "isResume": true,
              "documentType": "resume",
              "rejectReason": "",
              "fullName": "姓名",
              "email": "邮箱",
              "phone": "11位手机号",
              "summary": "个人简介",
              "expectedCity": "期望城市",
              "expectedSalary": "期望薪资",
              "skills": ["Java", "Spring Boot"],
              "educations": [
                {
                  "schoolName": "学校名称",
                  "degree": "学历，如 本科",
                  "major": "专业",
                  "duration": "起止时间",
                  "description": "在校经历"
                }
              ],
              "workExperiences": [
                {
                  "companyName": "公司名称",
                  "position": "岗位名称",
                  "duration": "起止时间",
                  "description": "工作内容与业绩"
                }
              ]
            }
            """;
}
