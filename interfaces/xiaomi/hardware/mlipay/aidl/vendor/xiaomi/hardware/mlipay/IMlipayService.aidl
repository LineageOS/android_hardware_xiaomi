//
// SPDX-FileCopyrightText: 2026 The LineageOS Project
// SPDX-License-Identifier: Apache-2.0
//

package vendor.xiaomi.hardware.mlipay;

@VintfStability
interface IMlipayService {
    int[] ifaa_get_idlist(int bioType);
    String ifaa_key_dump();
    int ifaa_key_get_version();
    int ifaa_key_load(String data_text, String sign_text);
    String ifaa_key_prepare();
    byte[] invoke_command(in byte[] sbuf, int sbuf_len);
}
