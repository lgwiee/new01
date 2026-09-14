package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * 第三方登录绑定状态，供个人中心决定"要不要显示账号安全设置"。
 *
 * <p>前端 {@code Profile.vue} 读的是 {@code res.data.isOauthUser}：
 * 为 true 时会隐藏「账号安全」Tab，并把邮箱/用户名的编辑按钮一起藏掉
 * （纯第三方账号没有本地密码，改了也没意义）。
 *
 * <p>字段用包装类型 Boolean 而不是 boolean：Lombok 对基本类型的
 * {@code boolean isXxx} 会生成 {@code isIsXxx()}，Jackson 推出来的属性名
 * 容易和前端对不上；包装类型生成 {@code getIsXxx()}，属性名稳定是 isXxx。
 */
@Data
public class OauthStatusResponse {

    /** Gitee 是否已绑定（user_oauth 表里有该用户的记录）。 */
    private Boolean giteeBound;

    /** 是否应被视为"第三方账号"（绑定过第三方且没有本地密码）。 */
    private Boolean isOauthUser;
}
