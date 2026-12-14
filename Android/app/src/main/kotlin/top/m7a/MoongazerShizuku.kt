@file:JvmName("MoongazerShizuku")
package top.m7a

import java.lang.Process

/**
 * 望月祈愿簿借 Shizuku shell 身份跑只读命令的入口。
 * Shizuku API 13 起 Shizuku.newProcess 已私有，改走三月七现成的 AIDL 进程协议，
 * 保持与设备端服务启动完全相同的授权校验和管道包装。
 */
fun openShell(argv: Array<String>): Process = startShizukuCommand(argv)
