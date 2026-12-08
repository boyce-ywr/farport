package com.ywr.farport.session

import com.ywr.farport.core.rdp.RdpLibrary

/**
 * 点 RDP 主机之后、开会话之前的检查结果。连接流程只有这三条路：**没有「导入组件包」这一条**——
 * 组件包是设置里的高级功能（替换内置的 so），不是连接的前置步骤。
 */
sealed interface RdpPreflight {
    /** 直接开会话。 */
    object Connect : RdpPreflight

    /** 组件就绪，但没存密码：就地输一次。 */
    object AskPassword : RdpPreflight

    /** 组件确实加载失败：提示一次（人话原因 + 详情 + 去设置的入口）。 */
    class Unavailable(val failure: RdpLibrary.Status.Failed) : RdpPreflight

    companion object {
        /** [status] 是 [RdpLibrary.load] 之后的状态。 */
        fun decide(status: RdpLibrary.Status, hasPassword: Boolean): RdpPreflight = when (status) {
            is RdpLibrary.Status.Failed -> Unavailable(status)
            // NotLoaded 在 load() 之后不会出现；真出现了也不是用户该处理的事，交给会话自己加载
            is RdpLibrary.Status.Ready, RdpLibrary.Status.NotLoaded -> if (hasPassword) Connect else AskPassword
        }
    }
}
