package org.tranquility.seedreporter;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.fleets.FleetFactoryV3;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.DefenderDataOverride;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageEntityGeneratorOld;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed;
import com.fs.starfarer.api.util.Misc;
import org.json.JSONArray;
import org.json.JSONException;
import org.lwjgl.util.vector.Vector2f;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static com.fs.starfarer.api.ui.MapParams.GRID_SIZE_MAP_UNITS;

public final class SEEDUtils {
    public static final boolean LUNALIB_ENABLED = Global.getSettings().getModManager().isModEnabled("lunalib");
    public static final String SETTING_RUN_ON_GAME_START = "runSEEDReportOnGameStart";
    public static final String SETTING_ADD_HASH_CODE_TO_OUTPUT = "addHashCodeToOutput";

    public static Set<String> convertJSONArrayToSet(JSONArray jsonArray) {
        if (jsonArray == null) return null;

        try {
            Set<String> stringSet = new HashSet<>();
            for (int i = 0; i < jsonArray.length(); i++)
                stringSet.add(jsonArray.getString(i));
            return stringSet;
        } catch (JSONException e) {
            return null;
        }
    }

    public static String getHyperspaceCoordinates(Vector2f center, LocationAPI loc) {
        Vector2f vec = loc.getLocation();
        return "%.2f LY (%.2f, %.2f)".formatted(Misc.getDistanceLY(center, vec), vec.getX() / GRID_SIZE_MAP_UNITS, vec.getY() / GRID_SIZE_MAP_UNITS);
    }

    public static int compareLocationDistances(LocationAPI loc1, LocationAPI loc2, Vector2f loc) {
        return Float.compare(Misc.getDistance(loc1.getLocation(), loc), Misc.getDistance(loc2.getLocation(), loc));
    }

    // From execute() in SalvageGenFromSeed.java
    public static CampaignFleetAPI generateSalvageDefenders(SectorEntityToken entity) {
        String specId = entity.getCustomEntityType();
        if (specId == null || entity.getMemoryWithoutUpdate().contains(MemFlags.SALVAGE_SPEC_ID_OVERRIDE))
            specId = entity.getMemoryWithoutUpdate().getString(MemFlags.SALVAGE_SPEC_ID_OVERRIDE);

        SalvageEntityGenDataSpec spec = SalvageEntityGeneratorOld.getSalvageSpec(specId);

        MemoryAPI memory = entity.getMemoryWithoutUpdate();

        long seed = memory.getLong(MemFlags.SALVAGE_SEED);

        // don't use seed directly so that results from different uses of it aren't tied together
        Random random = Misc.getRandom(seed, 0);

        DefenderDataOverride override = null;
        if (memory.contains(MemFlags.SALVAGE_DEFENDER_OVERRIDE))
            override = (DefenderDataOverride) memory.get(MemFlags.SALVAGE_DEFENDER_OVERRIDE);

        Random fleetRandom = Misc.getRandom(seed, 1);
        float strength = spec.getMinStr() + Math.round((spec.getMaxStr() - spec.getMinStr()) * fleetRandom.nextFloat());
        float prob = spec.getProbDefenders();

        if (override != null) {
            strength = override.minStr + Math.round((override.maxStr - override.minStr) * fleetRandom.nextFloat());
            prob = override.probDefenders;
        }

        String factionId = entity.getFaction().getId();
        if (spec.getDefFaction() != null) factionId = spec.getDefFaction();
        if (override != null && override.defFaction != null) factionId = override.defFaction;

        SalvageGenFromSeed.SDMParams p = new SalvageGenFromSeed.SDMParams();
        p.entity = entity;
        p.factionId = factionId;

        SalvageGenFromSeed.SalvageDefenderModificationPlugin plugin = Global.getSector().getGenericPlugins().pickPlugin(SalvageGenFromSeed.SalvageDefenderModificationPlugin.class, p);

        if (plugin != null) {
            strength = plugin.getStrength(p, strength, random, override != null);
            prob = plugin.getProbability(p, prob, random, override != null);
        }

        float probStation = spec.getProbStation();
        if (override != null) probStation = override.probStation;
        String stationRole = null;
        if (fleetRandom.nextFloat() < probStation) {
            stationRole = spec.getStationRole();
            if (override != null && override.stationRole != null) stationRole = override.stationRole;
        }

        // Create fleet
        if (((int) strength > 0 || stationRole != null) && random.nextFloat() < prob && !memory.getBoolean("$defenderFleetDefeated")) {
            float quality = spec.getDefQuality();
            if (plugin != null) quality = plugin.getQuality(p, quality, fleetRandom, override != null);

            FleetParamsV3 fParams = new FleetParamsV3(null, null, factionId, quality, FleetTypes.PATROL_SMALL, (int) strength, 0, 0, 0, 0, 0, 0);
            fParams.random = fleetRandom;
            FactionAPI faction = Global.getSector().getFaction(factionId);
            fParams.withOfficers = faction.getCustomBoolean(Factions.CUSTOM_OFFICERS_ON_AUTOMATED_DEFENSES);

            fParams.maxShipSize = (int) spec.getMaxDefenderSize();
            if (override != null) fParams.maxShipSize = override.maxDefenderSize;

            if (plugin != null)
                fParams.maxShipSize = (int) (plugin.getMaxSize(p, fParams.maxShipSize, random, override != null));

            fParams.minShipSize = (int) spec.getMinDefenderSize();
            if (override != null) fParams.minShipSize = override.minDefenderSize;

            if (plugin != null)
                fParams.minShipSize = (int) (plugin.getMinSize(p, fParams.minShipSize, random, override != null));

            CampaignFleetAPI defenders = FleetFactoryV3.createFleet(fParams);

            if (!defenders.isEmpty()) {
                defenders.getInflater().setRemoveAfterInflating(false);
                defenders.setName("Automated Defenses");

                if (stationRole != null) {
                    defenders.getFaction().pickShipAndAddToFleet(stationRole, FactionAPI.ShipPickParams.all(), defenders, fleetRandom);
                    defenders.getFleetData().sort();
                }

                defenders.clearAbilities();

                if (plugin != null) plugin.modifyFleet(p, defenders, fleetRandom, override != null);

                defenders.getFleetData().sort();
            }

            return defenders;
        }
        return null;
    }

    public record StarSystemAPIComparator(Vector2f center) implements Comparator<StarSystemAPI> {
        @Override
        public int compare(StarSystemAPI o1, StarSystemAPI o2) {
            int c = SEEDUtils.compareLocationDistances(o1, o2, center);
            if (c == 0) c = o1.getName().compareTo(o2.getName());
            return c;
        }
    }

    public static class PlanetAPIComparator implements Comparator<PlanetAPI> {
        @Override
        public int compare(PlanetAPI o1, PlanetAPI o2) {
            int c = Float.compare((o1.getMarket() != null ? o1.getMarket().getHazardValue() : Float.MAX_VALUE), (o2.getMarket() != null ? o2.getMarket().getHazardValue() : Float.MAX_VALUE));
            if (c == 0) c = o1.getName().compareTo(o2.getName());
            return c;
        }
    }
}