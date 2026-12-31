package com.cufiles.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.cufiles.core.NativePermission

/**
 * 原生通道权限的**实时**探测（唯一取事实的地方）。
 *
 * 为什么需要它（t6 抓到的 F-01 真因）：
 * 早先 `AccessModes.nativePermission` 全工程只有 `GrantProbe.refresh()` 一处写入，
 * 而它只在**授权页**执行。进程被系统回收后 `rememberSaveable` 把路由恢复成 Browser，
 * 授权页从不执行 → 缓存停在默认 `NONE` → 仓库判定「无权限」→ 两栏 0 项 + 锁图标。
 * 此时 `appops` 明明是 `allow`，纯粹是**缓存陈旧**。
 *
 * 修法分三层，本对象是第 1、2 层的事实来源：
 * 1. `NativeFileRepository` 通过 [read] **每次**直查系统，不再依赖缓存字段；
 * 2. `App.onCreate` / 浏览器 `ON_RESUME` 各补一次轻量探测，把缓存同步回真值；
 * 3. 权限错误态提供「去授权」自救入口。
 *
 * 硬约束：
 * - **纯读**：`Environment.isExternalStorageManager()` 与 `checkSelfPermission` 都不起
 *   binder 会话、不 fork 子进程、不碰网络，因此可以在冷启动同步调用而不抢首帧 CPU；
 * - **不抛异常**：任何 `Throwable` 都退化成 [NativePermission.NONE]（极端 ROM 上
 *   `isExternalStorageManager` 也可能因为服务被裁掉而抛）。
 */
object NativePermissionProbe {

    /**
     * 读取当前的原生权限事实。
     *
     * @param context 任意 Context（内部只用 application 级别能力，不会泄漏 Activity）。
     * @param sdkInt SDK 版本，默认取真实值；单测可注入。
     */
    fun read(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): NativePermission = try {
        if (sdkInt >= Build.VERSION_CODES.R) {
            // Android 11+ 主通道：「所有文件访问权限」。
            if (Environment.isExternalStorageManager()) {
                NativePermission.MANAGE_ALL
            } else {
                NativePermission.NONE
            }
        } else {
            // Android 7.0–10 降级通道：运行时 READ_EXTERNAL_STORAGE。
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) NativePermission.LEGACY_READ else NativePermission.NONE
        }
    } catch (_: Throwable) {
        NativePermission.NONE
    }
}
