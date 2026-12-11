package org.tranquility.seedreporter.lunalib;

import lunalib.lunaSettings.LunaSettings;
import lunalib.lunaSettings.LunaSettingsListener;
import org.tranquility.seedreporter.SEEDReport;
import org.tranquility.seedreporter.SEEDUtils;

public class SEEDLunaSettingsListener implements LunaSettingsListener {
    @Override
    public void settingsChanged(String s) {
        SEEDReport.runOnGameStart = Boolean.TRUE.equals(LunaSettings.getBoolean("seedreporter", SEEDUtils.SETTING_RUN_ON_GAME_START));
        SEEDReport.addHashCodeToOutput = Boolean.TRUE.equals(LunaSettings.getBoolean("seedreporter", SEEDUtils.SETTING_ADD_HASH_CODE_TO_OUTPUT));
    }
}