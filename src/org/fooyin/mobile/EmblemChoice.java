package org.fooyin.mobile;

import org.fooyin.mobile.unofficial.R;

enum EmblemChoice {
  WHITE_OUTLINE(5, "White dragon (outlined)", "MainActivity", R.drawable.ic_app_dragon_outline_white, R.drawable.ic_dragon_mono),
  MINT_OUTLINE(6, "Mint dragon (outlined)", "MintOutlineLauncher", R.drawable.ic_app_dragon_outline_mint, R.drawable.ic_dragon_mono),
  VIOLET_DRAGON(7, "Black dragon (violet eyes)", "VioletDragonLauncher", R.drawable.ic_app_dragon_violet, R.drawable.ic_dragon_mono),
  VIOLET_NOSTRILS(8, "Black dragon (violet eyes, nostrils)", "VioletNostrilsLauncher", R.drawable.ic_app_dragon_violet_nostrils, R.drawable.ic_dragon_mono),
  DRAGON(3, "Black-and-white dragon", "ScaledDragonLauncher", R.drawable.ic_app_dragon, R.drawable.ic_dragon_mono),
  MINT_DRAGON(4, "Mint dragon", "MintDragonLauncher", R.drawable.ic_app_dragon_mint, R.drawable.ic_dragon_mono),
  WOLF(0, "Black-and-white wolf", "WolfLauncher", R.drawable.ic_app, R.drawable.ic_wolf_mono),
  MINT_WOLF(1, "Original mint wolf", "MintLauncher", R.drawable.ic_app_mint, R.drawable.ic_wolf_mono),
  CLASSIC(2, "Classic equalizer", "ClassicLauncher", R.drawable.ic_app_classic, R.drawable.ic_wolf_mono);

  static final String KEY = "emblem_index";
  final int id;
  final String label;
  final String launcher;
  final int preview;
  final int smallIcon;

  EmblemChoice(int id, String label, String launcher, int preview, int smallIcon) {
    this.id = id;
    this.label = label;
    this.launcher = "org.fooyin.mobile." + launcher;
    this.preview = preview;
    this.smallIcon = smallIcon;
  }

  static EmblemChoice fromId(int id) {
    for (EmblemChoice emblem : values()) if (emblem.id == id) return emblem;
    return WHITE_OUTLINE;
  }
}
