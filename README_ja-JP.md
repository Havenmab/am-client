<div align="center">

# [MeiloX](https://github.com/NEORUAA/MeiloX)

<img src="./screenshot/logo.png" width="120px" style="border-radius:12px"/>

### Apple Music を忠実に再現した<br>複数の音源に対応する Android 向け音楽クライアント

![Android 12 以降](https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&amp;logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-blue)
![License](https://img.shields.io/badge/License-GPLv3-orange)
![Status](https://img.shields.io/badge/Development-In%20Progress-yellow)

</div>

---

Language: [中文](./README.md) | [English](./README_en-US.md) | **日本語**

## プロジェクトの概要

MeiloX は [Mei](https://github.com/ljyh223/Mei) をベースにした、複数の音源に対応する音楽クライアントです。標準で NetEase Cloud Music の音源が入っており、不要なら削除できます。**Jetpack Compose** で開発され、iOS 27 の Apple Music の使い心地を Android で再現することを目指しています。

プロジェクトの特徴

- Android で使える、**いちばん** iOS らしいアプリ。
- ある音源のモバイル向けプロトコルに完全対応した**初の**サードパーティ製クライアント。
- さまざまなカスタム音源を追加可能。

> MeiloX は個人が開発する非公式のオープンソースプロジェクトです。各音楽サービスの運営元や Apple とは関係ありません。<br>
> プロジェクト自体は音楽リソースを提供しておらず、音楽コンテンツおよび関連する著作権は、それぞれの権利者に帰属します。

## 機能の概要

- 特定の音源における Cookie/Mobile の完全なプロトコルによるログインと、アカウント情報の表示
- 曲、アルバム、アーティスト、プレイリストの検索
- 再生キュー、シャッフル再生、リピート再生、スリープタイマー
- 再生履歴、お気に入りの音楽、プレイリスト管理、ローカルのコレクション
- アルバムの詳細、アーティストのホーム、毎日のおすすめ、FM 再生
- 単語ごとの歌詞と、多言語歌詞の表示
- Apple Music スタイルのフルスクリーンプレーヤー、ミニプレーヤー、歌詞のフローティング表示
- ライト/ダークテーマ、動的なアルバム背景、Liquid Glass のインタラクション効果
- 標準搭載で削除も可能な NetEase Cloud Music 音源、サードパーティ製音源の追加、ユーザーが指定した順序での再生音源の自動切り替え
- [プラグインマーケット](https://github.com/MeiloX/MeiloX-Source-Registry)、起動時のバージョンチェックと自動更新。開発者は PR を提出して掲載できます

機能は継続的に調整中であり、実際に利用できる範囲はバージョンや音楽ソースのインターフェースの状態によって変わります。

音源の導入、設定、切り替えについては[音源の使い方](docs/music-sources.md)をご覧ください。開発者は[プラグイン仕様と SDK](docs/source-plugin-spec.md)および[アーキテクチャと互換性移行](docs/multi-source-architecture.md)も参照できます。

## 歌詞の共有

[Lyricon Provider](https://tomakino.github.io/lyricon/zh-cn/developer/provider/)、[SuperLyricApi](https://github.com/HChenX/SuperLyricApi)、[ColorOS Live Lyrics Bridge](https://github.com/Andrea-lyz/ColorOS-Live-Lyrics-Bridge) のインターフェースに対応しており、歌詞、単語ごとのタイミング、翻訳、再生状態を共有できます。

「設定 → 歌詞設定 → 歌詞の共有」にある「歌詞の共有を有効化」は、デフォルトでオンになっています。

## オープンソースへの謝辞

MeiloX のインターフェース、歌詞、基盤機能は、以下のプロジェクトにインスピレーションを受けるか、そのオープンソースコンポーネントを直接使用しています。すべての貢献者に感謝します。

- [Mei](https://github.com/ljyh223/Mei): アップストリームの Android プロジェクトと基盤機能
- [MeloX](https://github.com/youshen2/MeloX): iOS 版のリファレンス実装とプロダクトの方向性
- [Glasmio](https://github.com/NEORUAA/Glasmio): 高品質な iOS アニメーションとインターフェースライブラリ
- [amll-ttml-db](https://github.com/Steve-xmh/amll-ttml-db): 高品質な単語ごとの歌詞データ
- [accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui): 歌詞モデルとレンダリングコンポーネント
- [Lyricon](https://github.com/tomakino/lyricon): 歌詞表示プロバイダー SDK
- [SuperLyricApi](https://github.com/HChenX/SuperLyricApi): 歌詞の共有 SDK
- [ColorOS Live Lyrics Bridge](https://github.com/Andrea-lyz/ColorOS-Live-Lyrics-Bridge): ColorOS ロック画面歌詞インターフェース

## ライセンスとサードパーティ声明

MeiloX の本体コードは [GNU General Public License v3](LICENSE) の下で公開されています。MeiloX は Mei の派生プロジェクトであり、関連するアップストリームコードとリファレンス実装は、引き続き元の著作権とライセンスの制約を受けます。サードパーティのライブラリ、モデル、スクリプト、フォント、ビジュアル素材は、MeiloX が GPLv3 を使用しているからといって、自動的に GPLv3 になるわけではありません。

主な声明は以下のとおりです。

- [Mei](https://github.com/ljyh223/Mei) のアップストリームコードは Apache License 2.0 に従います
- [MeloX](https://github.com/youshen2/MeloX) の関連リファレンスコードは、同プロジェクトの GPLv3 条項に従います
- [Glasmio](https://github.com/NEORUAA/Glasmio) は Apache License 2.0 に従い、保持しているサードパーティコードの出典と帰属は [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES) に記載されています
- [amll-ttml-db](https://github.com/Steve-xmh/amll-ttml-db) と [accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui) は、それぞれのリポジトリで公表されているライセンスと帰属要件に従います
- BeatNet モデル、音声フィンガープリントランタイム、ONNX Runtime、PV Tool の派生コンテンツ、その他プロジェクトと共に配布されるコンポーネントは、それぞれのライセンス、著作権表示、再配布制限に従います

完全な出典、著作権の帰属、ライセンスへのリンク、特別な再配布要件については [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES) をお読みください。なお `res/font/sf_pro.ttf` は個人プロジェクトのリソースとしてのみ使用しています。ビルド成果物から単独で抽出したり、再配布したりしないでください。ビルド版を公開する前に、Apple のフォントライセンス条項を再確認してください。

## 画面プレビュー

<table width="100%">
  <tr>
    <td width="25%"><img src="./screenshot/2026-11-16/player/Screenshot_2026-11-16-12-17-40-602_com.neoruaa.meilox.jpg" width="100%" alt="Player screenshot 1"></td>
    <td width="25%"><img src="./screenshot/2026-11-16/player/Screenshot_2026-11-16-12-20-48-527_com.neoruaa.meilox.jpg" width="100%" alt="Player screenshot 2"></td>
    <td width="25%"><img src="./screenshot/2026-11-16/player/Screenshot_2026-11-16-12-20-04-075_com.neoruaa.meilox.jpg" width="100%" alt="Player screenshot 3"></td>
    <td width="25%"><img src="./screenshot/2026-11-16/player/Screenshot_2026-11-16-12-22-45-066_com.neoruaa.meilox.jpg" width="100%" alt="Player screenshot 4"></td>
  </tr>
  <tr>
    <td colspan="3" width="75%"><img src="./screenshot/2026-11-16/ui/pad/Screenshot_2026-11-16-13-36-58-88_b4ebea482d4eb8966c92221d11addacb.jpg" width="100%" alt="Tablet player screenshot"></td>
    <td width="25%"><img src="./screenshot/2026-11-16/player/Screenshot_2026-11-16-12-25-00-174_com.neoruaa.meilox.jpg" width="100%" alt="Player screenshot 5"></td>
  </tr>
</table>

<table>
  <tr>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-11-52-19-696_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 1"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-11-53-11-793_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 2"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-11-55-37-127_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 3"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-00-51-927_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 4"></td>
  </tr>
  <tr>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-02-20-868_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 5"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-16-08-010_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 6"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-07-37-859_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 7"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-09-58-456_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 8"></td>
  </tr>
  <tr>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-04-02-421_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 9"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-11-54-815_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 10"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-13-27-264_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 11"></td>
    <td><img src="./screenshot/2026-11-16/ui/phone/Screenshot_2026-11-16-12-13-58-153_com.neoruaa.meilox.jpg" width="200" alt="Phone screenshot 12"></td>
  </tr>
</table>

<table>
  <tr>
    <td><img src="./screenshot/2026-11-16/ui/pad/Screenshot_2026-11-16-13-45-46-10_b4ebea482d4eb8966c92221d11addacb.jpg" width="320" alt="Tablet screenshot 1"></td>
    <td><img src="./screenshot/2026-11-16/ui/pad/Screenshot_2026-11-16-13-42-08-96_b4ebea482d4eb8966c92221d11addacb.jpg" width="320" alt="Tablet screenshot 2"></td>
  </tr>
  <tr>
    <td><img src="./screenshot/2026-11-16/ui/pad/Screenshot_2026-11-16-13-37-33-42_b4ebea482d4eb8966c92221d11addacb.jpg" width="320" alt="Tablet screenshot 3"></td>
    <td><img src="./screenshot/2026-11-16/ui/pad/Screenshot_2026-11-16-13-35-15-01_b4ebea482d4eb8966c92221d11addacb.jpg" width="320" alt="Tablet screenshot 4"></td>
  </tr>
</table>

## ソースからビルド

JDK 21 と Android SDK 37.1 を使用します。デフォルトでは、同じ階層にある `../Glasmio` から最新のソースをビルドします。

```sh
git clone https://github.com/NEORUAA/Glasmio.git ../Glasmio
./gradlew :app:assembleDebug
```

最新リリース済みの Maven パッケージを使用する場合は、ソースの置き換えを明示的に無効化できます。

```sh
./gradlew -Pglasmio.source=false -Pglasmio.version=latest.release :app:assembleDebug
```

Glasmio のレンダラー、ナビゲーションビューおよびミニプレーヤーのネイティブアタッチメントアニメーションに関しては [Glasmio のドキュメント](docs/glasmio-integration.md) を参照してください。

## 免責事項


本プロジェクトは、学習と研究および個人的利用を目的としています。サードパーティ製の音源を通じて各サービスを利用する際は、現地の法令、各音楽サービスの利用規約、著作権に関する要件を遵守してください。プロジェクトの管理者は、サードパーティのサービスの提供状況、アカウントの状態、音楽コンテンツについて責任を負いません。

権利侵害のコンテンツ、ライセンスの記載漏れ、不正確な第三者に関する記述を発見した場合は [Issues](https://github.com/NEORUAA/MeiloX/issues) からメンテナにご連絡ください。

<div align="center">

**Made with Jetpack Compose ♥ MeiloX**

</div>
