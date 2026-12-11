package org.tranquility.seedreporter;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.econ.reach.CommodityMarketData;
import lunalib.lunaSettings.LunaSettings;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;
import org.tranquility.seedreporter.filters.CoronalTapFilter;
import org.tranquility.seedreporter.filters.ExceptionalOfficerFilter;
import org.tranquility.seedreporter.filters.PlanetFilter;
import org.tranquility.seedreporter.filters.StarSystemFilter;

import java.io.IOException;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import static com.fs.starfarer.api.ui.MapParams.GRID_SIZE_MAP_UNITS;

public class SEEDReport {
    public static boolean runOnGameStart;
    public static boolean addHashCodeToOutput;

    static {
        if (SEEDUtils.LUNALIB_ENABLED) {
            runOnGameStart = Boolean.TRUE.equals(LunaSettings.getBoolean("seedreporter", SEEDUtils.SETTING_RUN_ON_GAME_START));
            addHashCodeToOutput = Boolean.TRUE.equals(LunaSettings.getBoolean("seedreporter", SEEDUtils.SETTING_ADD_HASH_CODE_TO_OUTPUT));
        } else {
            runOnGameStart = Global.getSettings().getBoolean("seedreporter_" + SEEDUtils.SETTING_RUN_ON_GAME_START);
            addHashCodeToOutput = Global.getSettings().getBoolean("seedreporter_" + SEEDUtils.SETTING_ADD_HASH_CODE_TO_OUTPUT);
        }
    }

    private final static String REPORT_FILE_NAME = "seedreporter/%s.txt";
    private final static String REPORT_BORDER = "---------------------------------------- %s ----------------------------------------";
    private final static String SECTION_TITLE_BORDER = "\n========== %s ==========\n";
    private static Map<String, StarSystemFilter> starSystemFilterMap;
    private static Map<String, PlanetFilter> planetFilterMap;
    private static String coronalTapSystemFilter;
    private static boolean loadedSettings;

    /**
     * Reloads the 'seedreporterSettings.json' file
     */
    @SuppressWarnings("unchecked")
    public static void reloadSettings() {
        loadedSettings = false;

        JSONObject modSettings;
        try {
            modSettings = Global.getSettings().getMergedJSON("data/config/seedreporterConfig/seedreporterSettings.json");
        } catch (IOException | JSONException e) {
            throw new RuntimeException(e);
        }

        JSONObject starSystemFilterList = modSettings.optJSONObject("starSystemFilters");
        Set<String> usedPlanetFilters = new HashSet<>(); // To ensure only used planet filters are loaded
        if (starSystemFilterList != null) {
            starSystemFilterMap = new LinkedHashMap<>();

            // Check if execution order is specified
            JSONArray executionOrder = modSettings.optJSONArray("starSystemFilterExecutionOrder");

            if (executionOrder != null) {
                // Load filters in the specified order
                for (int i = 0; i < executionOrder.length(); i++) {
                    String filterId = executionOrder.optString(i);

                    if (starSystemFilterList.has(filterId)) {
                        JSONObject starSystemFilterSetting = starSystemFilterList.optJSONObject(filterId);
                        if (starSystemFilterSetting == null) continue;

                        Set<String> filterModsRequired = SEEDUtils.convertJSONArrayToSet(starSystemFilterSetting.optJSONArray("requiredMods"));
                        if (filterModsRequired == null || filterModsRequired.stream().allMatch((id) -> Global.getSettings().getModManager().isModEnabled(id))) {
                            StarSystemFilter newFilter = new StarSystemFilter(starSystemFilterSetting);
                            starSystemFilterMap.put(filterId, newFilter);

                            if (newFilter.hasPlanetsRequired != null)
                                usedPlanetFilters.addAll(newFilter.hasPlanetsRequired.keySet());
                            if (newFilter.hasPlanetsOneOf != null) usedPlanetFilters.addAll(newFilter.hasPlanetsOneOf);
                            if (newFilter.hasPlanetsOptional != null)
                                usedPlanetFilters.addAll(newFilter.hasPlanetsOptional);
                        } else
                            Global.getLogger(SEEDReport.class).warn("Skipping filter '%s' due to the following mods not being enabled: %s".formatted(filterId, Arrays.toString(filterModsRequired.stream().filter((id) -> !Global.getSettings().getModManager().isModEnabled(id)).toArray())));
                    } else
                        Global.getLogger(SEEDReport.class).error("Filter '%s' in 'starSystemFilterExecutionOrder' not found in 'starSystemFilters'!".formatted(filterId));
                }

                // Warn about filters defined but not in execution order
                for (Iterator<String> iter = starSystemFilterList.keys(); iter.hasNext(); ) {
                    String filterId = iter.next();
                    if (!starSystemFilterMap.containsKey(filterId)) {
                        JSONObject filterSettings = starSystemFilterList.optJSONObject(filterId);
                        if (filterSettings != null)
                            Global.getLogger(SEEDReport.class).warn("Ignoring filter '%s' due to filter not being found in 'starSystemFilterExecutionOrder'".formatted(filterId));
                    }
                }
            } else {
                Global.getLogger(SEEDReport.class).error("No filters will be run due to lack of 'starSystemFilterExecutionOrder'!");
            }
        }

        JSONObject planetFilterList = modSettings.optJSONObject("planetFilters");
        if (planetFilterList != null) {
            planetFilterMap = new LinkedHashMap<>();
            for (Iterator<String> iter = planetFilterList.keys(); iter.hasNext(); ) {
                String filterId = iter.next();
                if (!usedPlanetFilters.contains(filterId)) {
                    Global.getLogger(SEEDReport.class).info("Not loading planet filter '%s' due to being unused in 'starSystemFilters'".formatted(filterId));
                    continue;
                }

                JSONObject planetFilterSetting = planetFilterList.optJSONObject(filterId);
                if (planetFilterSetting == null) continue;

                PlanetFilter newFilter = new PlanetFilter(planetFilterSetting);
                planetFilterMap.put(filterId, newFilter);
            }
        }

        coronalTapSystemFilter = modSettings.optString("coronalTapSystemFilter", null);

        JSONObject exceptionalTemplateList = modSettings.optJSONObject("exceptionalOfficerTemplates");
        JSONArray exceptionalSearchArray = modSettings.optJSONArray("exceptionalOfficerSearch");

        ExceptionalOfficerFilter.refresh(exceptionalTemplateList, exceptionalSearchArray);

        loadedSettings = true;
    }

    /**
     * Runs a SEED report. SEED report settings will be reloaded if they were not already successfully loaded.
     *
     * @return String containing the report output
     */
    public String run() {
        if (!loadedSettings) reloadSettings();

        Vector2f centerOfMass = CommodityMarketData.computeCenterOfMass(null, null);

        // Run all planet filters
        Map<String, Map<StarSystemAPI, Set<PlanetAPI>>> planetFilterResults = new HashMap<>();
        for (String filterId : planetFilterMap.keySet()) {
            PlanetFilter planetFilter = planetFilterMap.get(filterId);
            planetFilterResults.put(filterId, planetFilter.run());
        }

        // Run all star system filters (can use planet filter results and other system filter results)
        // Filters are executed in order, so later filters can reference earlier ones via nearSystemFilters
        Map<String, Set<StarSystemAPI>> starSystemListMap = new LinkedHashMap<>();
        for (String filterId : starSystemFilterMap.keySet()) {
            StarSystemFilter systemFilter = starSystemFilterMap.get(filterId);
            starSystemListMap.put(filterId, systemFilter.run(centerOfMass, planetFilterResults, starSystemListMap));
        }

        StringBuilder print = new StringBuilder();
        print.append(REPORT_BORDER.formatted(Global.getSector().getSeedString()));
        print.append("\nMarket center of mass: (%.2f, %.2f)\n".formatted(centerOfMass.getX() / GRID_SIZE_MAP_UNITS, centerOfMass.getY() / GRID_SIZE_MAP_UNITS));

        // Printing star system filter lists
        StringBuilder filterShorthand = new StringBuilder();
        boolean saveShorthandPass = false;
        for (String filterId : starSystemListMap.keySet()) {
            StarSystemFilter systemFilter = starSystemFilterMap.get(filterId);
            print.append(SECTION_TITLE_BORDER.formatted((systemFilter.saveShorthand != null ? "{%s%s} ".formatted(systemFilter.saveShorthand, (systemFilter.saveShorthandMatchesAtLeast > 1 ? ":" + systemFilter.saveShorthandMatchesAtLeast : "")) : "") + systemFilter.filterName));

            Set<StarSystemAPI> starSystemsInFilter = starSystemListMap.get(filterId);
            for (StarSystemAPI system : starSystemsInFilter) {
                print.append("%s - %s\n".formatted(SEEDUtils.getHyperspaceCoordinates(centerOfMass, system), system.getName()));

                // If this filter specifies planet requirements, show which planets matched
                boolean containsPlanetsRequired = systemFilter.hasPlanetsRequired != null && !systemFilter.hasPlanetsRequired.isEmpty();
                boolean containsPlanetsOneOf = systemFilter.hasPlanetsOneOf != null && !systemFilter.hasPlanetsOneOf.isEmpty();
                boolean containsPlanetsOptional = systemFilter.hasPlanetsOptional != null && !systemFilter.hasPlanetsOptional.isEmpty();
                if (containsPlanetsRequired || containsPlanetsOneOf || containsPlanetsOptional) {
                    // Map planets to their matching filter names
                    Map<PlanetAPI, Set<String>> planetToFilterNames = new HashMap<>();

                    // Collect required planets and their filter names
                    Set<PlanetAPI> requiredPlanets = new HashSet<>();
                    if (containsPlanetsRequired) for (String planetFilterId : systemFilter.hasPlanetsRequired.keySet())
                        if (planetFilterResults.containsKey(planetFilterId) && planetFilterResults.get(planetFilterId).containsKey(system)) {
                            PlanetFilter filter = planetFilterMap.get(planetFilterId);
                            for (PlanetAPI planet : planetFilterResults.get(planetFilterId).get(system)) {
                                requiredPlanets.add(planet);
                                planetToFilterNames.computeIfAbsent(planet, k -> new HashSet<>()).add(filter.filterName);
                            }
                        }


                    // Collect oneOf planets and their filter names
                    Set<PlanetAPI> oneOfPlanets = new HashSet<>();
                    if (containsPlanetsOneOf) for (String planetFilterId : systemFilter.hasPlanetsOneOf)
                        if (planetFilterResults.containsKey(planetFilterId) && planetFilterResults.get(planetFilterId).containsKey(system)) {
                            PlanetFilter filter = planetFilterMap.get(planetFilterId);
                            for (PlanetAPI planet : planetFilterResults.get(planetFilterId).get(system)) {
                                oneOfPlanets.add(planet);
                                planetToFilterNames.computeIfAbsent(planet, k -> new HashSet<>()).add(filter.filterName);
                            }
                        }

                    // Print required and oneOf planets (no prefix)
                    Set<PlanetAPI> allMatchingPlanets = new TreeSet<>(new SEEDUtils.PlanetAPIComparator());
                    allMatchingPlanets.addAll(requiredPlanets);
                    allMatchingPlanets.addAll(oneOfPlanets);
                    for (PlanetAPI planet : allMatchingPlanets) {
                        Set<String> filterNames = planetToFilterNames.get(planet);
                        String filterNameStr = filterNames != null ? String.join(", ", filterNames) : "";
                        if (planet.getMarket() != null) // Stars have no markets
                            print.append("  %.0f%%, %s (%s)\n".formatted(planet.getMarket().getHazardValue() * 100f, planet.getName(), filterNameStr));
                        else print.append("  %s (%s)\n".formatted(planet.getName(), filterNameStr));
                    }

                    // Collect optional planets and their filter names
                    Set<PlanetAPI> optionalPlanets = new TreeSet<>(new SEEDUtils.PlanetAPIComparator());
                    if (containsPlanetsOptional) for (String planetFilterId : systemFilter.hasPlanetsOptional)
                        if (planetFilterResults.containsKey(planetFilterId) && planetFilterResults.get(planetFilterId).containsKey(system)) {
                            PlanetFilter filter = planetFilterMap.get(planetFilterId);
                            for (PlanetAPI planet : planetFilterResults.get(planetFilterId).get(system)) {
                                optionalPlanets.add(planet);
                                planetToFilterNames.computeIfAbsent(planet, k -> new HashSet<>()).add(filter.filterName);
                            }
                        }

                    // Print optional planets (with + prefix)
                    for (PlanetAPI planet : optionalPlanets)
                        if (!allMatchingPlanets.contains(planet)) {  // Don't duplicate if already shown
                            Set<String> filterNames = planetToFilterNames.get(planet);
                            String filterNameStr = filterNames != null ? String.join(", ", filterNames) : "";
                            if (planet.getMarket() != null) // Stars have no markets
                                print.append("  + %.0f%%, %s (%s)\n".formatted(planet.getMarket().getHazardValue() * 100f, planet.getName(), filterNameStr));
                            else print.append("  + %s (%s)\n".formatted(planet.getName(), filterNameStr));
                        }
                }

                // Show required proximity features
                if (systemFilter.nearSystemFiltersRequired != null && !systemFilter.nearSystemFiltersRequired.isEmpty())
                    for (String systemFilterId : systemFilter.nearSystemFiltersRequired.keySet()) {
                        float maxDistance = systemFilter.nearSystemFiltersRequired.get(systemFilterId);

                        if (starSystemListMap.containsKey(systemFilterId)) {
                            if (maxDistance <= 0f) {
                                // System IS in the filter
                                StarSystemFilter requiredFilter = starSystemFilterMap.get(systemFilterId);
                                print.append("  * Matches '%s'\n".formatted(requiredFilter.filterName));
                            } else {
                                // Find nearest system for display
                                StarSystemAPI nearestSystem = null;
                                float nearestDistance = Float.MAX_VALUE;
                                for (StarSystemAPI filterSystem : starSystemListMap.get(systemFilterId)) {
                                    float distance = Misc.getDistanceLY(filterSystem.getLocation(), system.getLocation());
                                    if (distance <= maxDistance && distance < nearestDistance) {
                                        nearestSystem = filterSystem;
                                        nearestDistance = distance;
                                    }
                                }
                                if (nearestSystem != null) {
                                    StarSystemFilter requiredFilter = starSystemFilterMap.get(systemFilterId);
                                    print.append("  * Within %.1f LY of '%s' (%s)\n".formatted(nearestDistance, requiredFilter.filterName, nearestSystem.getName()));
                                }
                            }
                        }
                    }

                // Show optional proximity features
                if (systemFilter.nearSystemFiltersOptional != null && !systemFilter.nearSystemFiltersOptional.isEmpty())
                    for (String systemFilterId : systemFilter.nearSystemFiltersOptional.keySet()) {
                        float maxDistance = systemFilter.nearSystemFiltersOptional.get(systemFilterId);

                        if (starSystemListMap.containsKey(systemFilterId)) {
                            boolean isNear = false;
                            StarSystemAPI nearestSystem = null;
                            float nearestDistance = Float.MAX_VALUE;

                            if (maxDistance <= 0f) {
                                // Check if system IS in the filter
                                if (starSystemListMap.get(systemFilterId).contains(system)) isNear = true;
                            } else for (StarSystemAPI filterSystem : starSystemListMap.get(systemFilterId)) {
                                float distance = Misc.getDistanceLY(filterSystem.getLocation(), system.getLocation());
                                if (distance <= maxDistance && distance < nearestDistance) {
                                    isNear = true;
                                    nearestSystem = filterSystem;
                                    nearestDistance = distance;
                                }
                            }

                            if (isNear) {
                                StarSystemFilter optionalFilter = starSystemFilterMap.get(systemFilterId);
                                if (maxDistance <= 0f)
                                    print.append("  + Matches '%s'\n".formatted(optionalFilter.filterName));
                                else
                                    print.append("  + Within %.1f LY of '%s' (%s)\n".formatted(nearestDistance, optionalFilter.filterName, nearestSystem.getName()));

                            }
                        }
                    }
            }

            if (systemFilter.saveShorthand != null && !starSystemsInFilter.isEmpty()) {
                if (starSystemsInFilter.size() >= systemFilter.saveShorthandMatchesAtLeast) saveShorthandPass = true;
                else if (!systemFilter.saveShorthandShowAlways) continue;

                filterShorthand.append("%s:%d,".formatted(systemFilter.saveShorthand, starSystemsInFilter.size()));
            }
        }
        if (!filterShorthand.isEmpty())
            filterShorthand.replace(filterShorthand.length() - 1, filterShorthand.length(), "");

        ExceptionalOfficerFilter exceptionalFilter = new ExceptionalOfficerFilter();
        print.append(SECTION_TITLE_BORDER.formatted("Exceptional officer pods"));
        print.append(exceptionalFilter.run(centerOfMass));

        CoronalTapFilter coronalTapFilter = new CoronalTapFilter();
        if (coronalTapSystemFilter != null) {
            print.append(SECTION_TITLE_BORDER.formatted("Coronal Hypershunt ship variants"));
            print.append(coronalTapFilter.run(centerOfMass, starSystemListMap.get(coronalTapSystemFilter).stream().sorted(new SEEDUtils.StarSystemAPIComparator(centerOfMass)).toList()));
        }

        print.append(REPORT_BORDER.formatted(Global.getSector().getSeedString())); // End of the SEED report

        if (exceptionalFilter.exceptionalFilterPass || coronalTapFilter.sameDefenderVariants || saveShorthandPass) {
            String seedString = getSeedString(exceptionalFilter, coronalTapFilter, filterShorthand);
            if (addHashCodeToOutput) seedString += " HC:" + print.toString().hashCode();

            if (saveShorthandPass) print.append("\nFound a star system matching a \"saveShorthand\" filter!");

            if (exceptionalFilter.exceptionalFilterPass)
                print.append("\nFound a combination of exceptional officers with the specified requirements!");

            if (coronalTapFilter.sameDefenderVariants)
                print.append("\nFound all Coronal Hypershunt defender variants to be identical! Defeat them in-battle to verify their weapon drops!");

            try {
                String versionSeedsKey = LocalDate.now() + " " + Global.getSettings().getGameVersion();
                String fileName = REPORT_FILE_NAME.formatted(versionSeedsKey);

                String fileText = Global.getSettings().fileExistsInCommon(fileName) ? Global.getSettings().readTextFileFromCommon(fileName) : "";
                fileText += seedString + "\n";

                // Avoid saving seeds if file size exceeds 1 MB - as per writeTextFileToCommon() limits
                if (fileText.length() > 1048576) {
                    print.append("Not writing seed to 'Starsector/saves/common/%s' due to exceeding 1 MB file write limit.\n\"%s\"".formatted(fileName, seedString));
                } else {
                    // writeTextFileToCommon() also has a 50 MB write limit per session
                    Global.getSettings().writeTextFileToCommon(fileName, fileText);
                    print.append("\nWrote seed to 'Starsector/saves/common/%s':\n\"%s\"".formatted(fileName, seedString));
                }
            } catch (RuntimeException | IOException e) {
                print.append("\nFailed to write seed to file!\n").append(e);
                return print.toString();
            }
        }

        return print.toString();
    }

    private static String getSeedString(ExceptionalOfficerFilter exceptionalFilter, CoronalTapFilter coronalTapFilter, StringBuilder filterShorthand) {
        StringBuilder seedString = new StringBuilder(Global.getSector().getSeedString());
        String[] shorthands = {exceptionalFilter.exceptionalFilterPass ? "!EO" : null, coronalTapFilter.sameDefenderVariants ? "!DV" : null, !filterShorthand.isEmpty() ? filterShorthand.toString() : null};
        seedString.append(": {%s}".formatted(Arrays.stream(shorthands).filter(Objects::nonNull).collect(Collectors.joining(","))));
        seedString.append(" ").append(exceptionalFilter.exceptionalShorthand);
        seedString.append(" ").append(coronalTapFilter.variantShorthand);
        return seedString.toString();
    }
}