package com.nkyuu.dooropener

/**
 * 仅在 CRC 有效、命令字匹配（0x0D）且结果码属于允许携带链式密钥的集合（0/23/27）时，
 * 才允许将响应帧中的链式密钥落盘；24/25 等失败帧及错命令字帧一律禁止覆盖本地凭证。
 */
internal fun nfcCredentialPersistenceTarget(response: DoorResponse): String? =
    if (response.crcValid == true &&
        response.commandId == DoorCrypto.NFC_SUBCOMMAND_ID &&
        (response.resultCode == 0 || response.resultCode == 23 || response.resultCode == 27)
    ) {
        response.updatedCredentialHex
    } else {
        null
    }
