# VIVE Flow ハードウェア・Wave Runtime・Sill プロトコル知見集

**HTC VIVE Flow**（`htc_hue`, Android 9 / API 28, Snapdragon XR1 / Adreno 615, Wave Runtime `4.5.0`, Wave Native SDK `5.6.0`）の実機検証で確認した制約や仕様のメモです。

[English](hardware-notes.md) | **日本語**

---

## 1. ディスプレイ・GPU・デコーダの実測上限

| 項目 | 実測値 | 設計上の影響 |
|---|---|---|
| 物理パネル | 片眼 `1600×1600`, `75.00 Hz` LCD（視野角 約 100° / 約 16 PPD） | 1 フレーム予算 `13.333 ms`、単一バッファ ATW の片眼予算 `6.667 ms`。 |
| Wave 既定レンダーターゲット | `WVR_GetRenderTargetSize()` → `1440×1440` | 背景の水平線 LUT は高周波ディテールがないため左右眼バッファを `256×256` へ軽量化し、解像度予算を Desktop Overlay へ集中させる。 |
| HEVC ハードウェアデコーダ | `OMX.qcom.video.decoder.hevc` | 最大対応解像度は **`4096×2304`**。実測スループットは `1920×1080 @ 254 fps`、`2560×1440 @ 144 fps`、`2880×1800 @ 101 fps`。5K Retina（`5120×2880`）は上限超過のため自動で `captureScale=1` へフォールバックする。 |
| AAC-ELD デコーダ | `OMX.google.aac.decoder` (FDK-AAC) | Apple の 41 バイト `esds` クッキーから生の `AudioSpecificConfig`（`F8E65000`）を取り出せば 48 kHz ステレオを低遅延デコード可能。 |
| 異方性フィルタ | `GL_EXT_texture_filter_anisotropic` 最大 `4.0×` | Desktop 2D `WVR_TextureQueue` へ適用。 |

---

## 2. Wave Runtime 4.5.0 の固有挙動

### 2.1 `WVR_SubmitFrameLayers` の制約
- **2D テクスチャ必須**: `WVR_TextureLayerType_Overlay` は `WVR_TextureTarget_2D` のみ受理し、`SurfaceTexture` の `GL_TEXTURE_EXTERNAL_OES` を直接渡せない。`WVR_TextureQueue` への `OES → 2D` パスが必要になる。
- **Cylinder ジオメトリの仕様**:
  - `poseTransform` は画面表面ではなく **円柱の中心軸** を指す。ユーザーから距離 `distanceMeters` に曲面を置くには、中心軸を `distanceMeters - effectiveRadius` へ配置する。
  - `size.z` には **`1.0f`** を指定する（`0.0f` のままだと円柱が潰れる）。
  - 水平弧角は `width / radius <= 2.6 rad` に制限して破綻を防ぐ。
- **実用上のレイヤー数上限**: `WVR_GetMaxFrameLayerCount()` は `4` を返すが、透過の 4 枚目（2 枚目の Overlay）を提出すると Adreno 615 の単一バッファ ATW が毎眼 `7–8 ms`（片眼予算 `6.67 ms` 超過）となり、エラーを返さないまま `WVR_SubmitFrameLayers` が VSync チェックポイント飢餓でハングし、`VRWatchDog` がプロセスを強制終了させる。提出は **常時 3 レイヤー固定**（左眼・右眼・Opaque Desktop Overlay）とし、UI は Desktop FBO 内で合成する。

### 2.2 VSync・クロックレベル・ATW 調整
- **TimeWarp Stabilized Mode (`TWS`) の無効化**: `WVR_EnableTimeWarpStabilizedMode(WVR_TimeWarpStabilizedMode_Off)` を呼ばないと、フレームレート抑制や余分な遅延が入る場合がある。
- **スリープ復帰後の `PerfLevel Maximum` 再設定**: 未装着スリープ等（`dt > 200 ms`）からの復帰後はクロック設定が戻ることがあるため、`WVR_SetPerformanceLevels(WVR_PerfLevel_Maximum, WVR_PerfLevel_Maximum)` を再実行する。
- **レンダースレッド優先度**: `setpriority(PRIO_PROCESS, 0, -8)`（`URGENT_DISPLAY` 相当）で MediaCodec やネットワークスレッドとのスケジューリング干渉を抑える。
- **起動直後のシェーダーコンパイル対策**: 起動後約 2 秒間、Wave 内部の `RENDER_RMGL` が非同期シェーダーコンパイルを行うため一時的に GPU が重くなる。`FramePacer` で `>15.2 ms` を検知して一時的にデスクトップ更新を 37.5 Hz へ間引き、20 フレーム連続安定で自動解除することで 75 Hz の頭部追従を維持する。

### 2.3 未装着（オフヘッド）検知
`WVR_EventType_RenderingToBePaused` だけでは取りこぼすスリープ遷移があるため、次の 3 系統を組み合わせている。
1. Android `Activity.onPause` / `onResume`
2. Wave `WVR_EventType_RenderingToBePaused` / `RenderingToBeResumed`
3. 75 Hz レンダースレッド心拍監視（`>1200 ms` 停止で一時停止、`<1000 ms` 回復で再開）

---

## 3. 純正 3DoF コントローラーの実機マッピング

`WVR_GetInputMappingTable` のプローブで確認した仕様:
- **トラッキング**: `3DoF`（姿勢＋Wave `ArmModel` による推定位置）。
- **物理入力**: `Trigger`（ボタン・タッチ）、`Touchpad`（2D アナログ・ボタン・タッチ）、`Menu`（ボタン）、`DPad_Up` / `Down` / `Left` / `Right`（ボタン）。`Grip`・`Bumper`・`Thumbstick` は物理的に存在しない。
- **静電容量タッチパッドの特性**: 指を離す瞬間に 1 フレームだけ大きな座標飛び（`|Δ| >= 0.55`）が出ることがあるため、`>= 0.55` のスパイク除去、`0.06` のスライドデッドゾーン、および既定での `Trigger` 保護を実装している。
- **ハンドトラッキング**: キーボード入力中の誤反応を避けるため、`AndroidManifest.xml` で `wave.feature.handtracking` を要求していない。

---

## 4. Sill ワイヤプロトコルと AAC-ELD 音声

### 4.1 フレーミングとハンドシェイク（`third_party/sill`）
- **ヘッダ形式**: 14 バイト Big-Endian（`uint32` ペイロード長、`uint8` `StreamMessageKind`、`uint8` フラグ、`double` ホスト時刻［秒］）。
- **USB 平文セッション（`adb reverse tcp:17455`）の流れ**:
  1. クライアントが `kind 3 (Hello)` JSON と `kind 11 (Viewport)` JSON を送信。
  2. ホストから `kind 2 (WindowList)`, `kind 16 (HostSettings)`, `kind 0 (ParameterSets)`（VPS/SPS/PPS）, `kind 27 (AudioFormat)` が届き、続けて `kind 1 (VideoFrame)`, `kind 28 (AudioPackets)`, `kind 26 (MacPointer)` が流れる。
  3. クライアントは仮想ディスプレイ検出時に `kind 47 (SelectDisplay)`、設定変更時に `kind 17 (ChangeSettings)`、復旧時に `kind 44 (KeyframeRequest)`、さらに 1 Hz で `kind 4 (Ping)` と `kind 12 (ClientStats)` を送る。
  4. `kind 1 (VideoFrame)` は `hvcC` 長さプレフィックス形式（`nalLen = 4`）。`SillWire.convertHvccToAnnexB` で 4 バイト長を `00 00 00 01` へインプレース書換してコピーを避ける。

### 4.2 Apple 41 バイト `esds` クッキー → Android `csd-0`
- macOS の `AudioConverter` は `kind 27 (AudioFormat)` に 41 バイトの MP4 `esds` マジッククッキーを含める。
- Android の `OMX.google.aac.decoder` が要求するのはその内側の `DecoderSpecificInfo`（タグ `0x05`）の生 `AudioSpecificConfig` であり、48 kHz ステレオ AAC-ELD では 4 バイト **`F8 E6 50 00`**（Audio Object Type `39`, 48 kHz, 2 ch, 480 samples/frame）になる。
- `AacEsdsParser.extractAudioSpecificConfig()` が ISO 14496-1 記述子ツリー（`0x03 → 0x04 → 0x05`）を辿ってこの 4 バイトを取り出す。

---

## 5. 検証して不採用にした手法

- **5-Tap FidelityFX CAS 後処理シャープニング**: Adreno 615 上でフラグメント負荷が高く定期的な VSync 落ちと輪郭リンギングを招いたうえ、根本原因（`>2×` ATW 縮小による折り返し）を解決しなかったため廃止。視野角連動レイヤー幅＋4-tap RGSS プレフィルタへ置換。
- **第 4 Wave Overlay レイヤーでの HUD 描画**: 単一バッファ ATW の `6.67 ms` 予算を超過し `WVR_SubmitFrameLayers` デッドロックを起こすため廃止。Desktop FBO 内合成へ置換。
- **入力キューでの単発 P フレーム間引き**: HEVC のフレーム間 DPB 参照が壊れ次の IDR までブロックノイズが出るため廃止。IDR 優先スキップ＋溢れ時 IDR ゲート（`ReferenceSafeFrameQueue`）およびデコード後出力側での最新フレーム優先排出へ置換。
