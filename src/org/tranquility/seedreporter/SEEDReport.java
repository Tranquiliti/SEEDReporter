package org.tranquility.seedreporter;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.econ.reach.CommodityMarketData;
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

import static com.fs.starfarer.api.ui.MapParams.GRID_SIZE_MAP_UNITS;
import static org.tranquility.seedreporter.SEEDUtils.SETTING_RUN_ON_GAME_START;
import static org.tranquility.seedreporter.SEEDUtils.getHyperspaceCoordinates;

// TODO: refactor this whole class to be less bloated
// TODO: add sorting for report output so it is always the same way each run of the same seed
// TODO: remove (or disabled by default) the time-traveller option, as it is no longer reliable for seeds
public class SEEDReport {
    public static boolean runOnGameStart = Global.getSettings().getBoolean(SETTING_RUN_ON_GAME_START);

    private final static String REPORT_FILE_NAME = "seedreporter_savedSeeds.json";
    private final static String REPORT_BORDER = "---------------------------------------- %s ----------------------------------------";
    private final static String SECTION_TITLE_BORDER = "\n========== %s ==========\n";
    private static Map<String, StarSystemFilter> starSystemFilterMap;
    private static Map<String, PlanetFilter> planetFilterMap;
    private static String tesseractStarSystemFilter;
    private static boolean loadedSettings;

    /**
     * Reloads the "seedreporter" field in seedreporterSettings.json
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
            starSystemFilterMap = new LinkedHashMap<>(); // LinkedHashMap to maintain filter order

            // Check if execution order is specified
            JSONArray executionOrder = modSettings.optJSONArray("starSystemFilterExecutionOrder");

            if (executionOrder != null) {
                // Load filters in the specified order
                for (int i = 0; i < executionOrder.length(); i++) {
                    String filterId = executionOrder.optString(i);

                    if (starSystemFilterList.has(filterId)) {
                        JSONObject starSystemFilterSetting = starSystemFilterList.optJSONObject(filterId);
                        if (starSystemFilterSetting == null) continue;

                        if (starSystemFilterSetting.optBoolean("isEnabled", true)) {
                            StarSystemFilter newFilter = new StarSystemFilter(starSystemFilterSetting);
                            starSystemFilterMap.put(filterId, newFilter);

                            if (newFilter.hasPlanetsRequired != null)
                                usedPlanetFilters.addAll(newFilter.hasPlanetsRequired.keySet());
                            if (newFilter.hasPlanetsOneOf != null) usedPlanetFilters.addAll(newFilter.hasPlanetsOneOf);
                            if (newFilter.hasPlanetsOptional != null)
                                usedPlanetFilters.addAll(newFilter.hasPlanetsOptional);
                        }
                    } else
                        Global.getLogger(SEEDReport.class).warn("Filter '%s' in execution order not found in starSystemFilters".formatted(filterId));
                }

                // Warn about filters defined but not in execution order
                for (Iterator<String> iter = starSystemFilterList.keys(); iter.hasNext(); ) {
                    String filterId = iter.next();
                    if (!starSystemFilterMap.containsKey(filterId)) {
                        JSONObject filterSettings = starSystemFilterList.optJSONObject(filterId);
                        if (filterSettings != null && filterSettings.optBoolean("isEnabled", true))
                            Global.getLogger(SEEDReport.class).warn("Enabled filter '%s' not in execution order - will not run".formatted(filterId));
                    }
                }
            } else {
                // Fallback to unordered iteration
                Global.getLogger(SEEDReport.class).warn("No starSystemFilterExecutionOrder specified - using unpredictable order from JSONObject.keys()");
                for (Iterator<String> iter = starSystemFilterList.keys(); iter.hasNext(); ) {
                    String filterId = iter.next();

                    JSONObject starSystemFilterSetting = starSystemFilterList.optJSONObject(filterId);
                    if (starSystemFilterSetting == null) continue;

                    if (starSystemFilterSetting.optBoolean("isEnabled", true)) {
                        StarSystemFilter newFilter = new StarSystemFilter(starSystemFilterSetting);
                        starSystemFilterMap.put(filterId, newFilter);
                    }
                }
            }
        }

        JSONObject planetFilterList = modSettings.optJSONObject("planetFilters");
        if (planetFilterList != null) {
            planetFilterMap = new HashMap<>();
            for (Iterator<String> iter = planetFilterList.keys(); iter.hasNext(); ) {
                String filterId = iter.next();
                if (!usedPlanetFilters.contains(filterId)) continue;

                JSONObject planetFilterSetting = planetFilterList.optJSONObject(filterId);
                if (planetFilterSetting == null) continue;

                PlanetFilter newFilter = new PlanetFilter(planetFilterSetting);
                planetFilterMap.put(filterId, newFilter);
            }
        }

        tesseractStarSystemFilter = modSettings.optString("tesseractStarSystemFilter", null);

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
        for (String filterId : starSystemListMap.keySet()) {
            StarSystemFilter systemFilter = starSystemFilterMap.get(filterId);
            print.append(SECTION_TITLE_BORDER.formatted(systemFilter.saveShorthand != null ? "{%s} ".formatted(systemFilter.saveShorthand) + systemFilter.filterName : systemFilter.filterName));

            for (StarSystemAPI system : starSystemListMap.get(filterId)) {
                print.append("%s - %s\n".formatted(getHyperspaceCoordinates(centerOfMass, system), system.getName()));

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


                    // Collect optional planets and their filter names
                    Set<PlanetAPI> optionalPlanets = new HashSet<>();
                    if (containsPlanetsOptional) for (String planetFilterId : systemFilter.hasPlanetsOptional)
                        if (planetFilterResults.containsKey(planetFilterId) && planetFilterResults.get(planetFilterId).containsKey(system)) {
                            PlanetFilter filter = planetFilterMap.get(planetFilterId);
                            for (PlanetAPI planet : planetFilterResults.get(planetFilterId).get(system)) {
                                optionalPlanets.add(planet);
                                planetToFilterNames.computeIfAbsent(planet, k -> new HashSet<>()).add(filter.filterName);
                            }
                        }


                    // Print required and oneOf planets (no prefix)
                    Set<PlanetAPI> allMatchingPlanets = new HashSet<>();
                    allMatchingPlanets.addAll(requiredPlanets);
                    allMatchingPlanets.addAll(oneOfPlanets);
                    for (PlanetAPI planet : allMatchingPlanets) {
                        Set<String> filterNames = planetToFilterNames.get(planet);
                        String filterNameStr = filterNames != null ? String.join(", ", filterNames) : "";
                        if (planet.getMarket() != null) // Stars have no markets
                            print.append("  %.0f%%, %s (%s)\n".formatted(planet.getMarket().getHazardValue() * 100f, planet.getName(), filterNameStr));
                        else print.append("  %s (%s)\n".formatted(planet.getName(), filterNameStr));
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

            if (systemFilter.saveShorthand != null && !starSystemListMap.get(filterId).isEmpty()) {
                if (!filterShorthand.isEmpty()) filterShorthand.append(",");
                filterShorthand.append(systemFilter.saveShorthand);
            }
        }

        ExceptionalOfficerFilter exceptionalFilter = new ExceptionalOfficerFilter();
        print.append(SECTION_TITLE_BORDER.formatted("Exceptional officer pods"));
        print.append(exceptionalFilter.run(centerOfMass));

        CoronalTapFilter coronalTapFilter = new CoronalTapFilter();
        if (tesseractStarSystemFilter != null) {
            print.append(SECTION_TITLE_BORDER.formatted("Coronal Hypershunt ship variants"));
            print.append(coronalTapFilter.run(centerOfMass, starSystemListMap.get(tesseractStarSystemFilter)));
        }

        print.append(REPORT_BORDER.formatted(Global.getSector().getSeedString()));

        if (!filterShorthand.isEmpty() || exceptionalFilter.exceptionalFilterPass || coronalTapFilter.sameTesseractVariants) {
            String seedString = getSeedString(exceptionalFilter, coronalTapFilter, filterShorthand, print.toString().hashCode());
            try {
                JSONObject json = Global.getSettings().fileExistsInCommon(REPORT_FILE_NAME) ? Global.getSettings().readJSONFromCommon(REPORT_FILE_NAME, false) : new JSONObject();

                String versionSeedsKey = Global.getSettings().getGameVersion() + " " + LocalDate.now();
                if (!json.has(versionSeedsKey)) json.put(versionSeedsKey, new JSONArray());
                json.getJSONArray(versionSeedsKey).put(seedString);

                Global.getSettings().writeJSONToCommon(REPORT_FILE_NAME, json, false);
            } catch (JSONException | IOException e) {
                print.append("\nFailed to write seed to file!\n").append(e);
                return print.toString();
            }

            if (!filterShorthand.isEmpty())
                print.append("\nFound a system or planet matching a \"saveShorthand\" filter!");

            if (exceptionalFilter.exceptionalFilterPass)
                print.append("\nFound a combination of exceptional officers with the specified requirements!");

            if (coronalTapFilter.sameTesseractVariants)
                print.append("\nFound all Tesseract variants to be identical! Defeat them in-battle to verify their weapon drops!");

            print.append("\nWrote seed to Starsector/saves/common/%s:\n\"%s\"".formatted(REPORT_FILE_NAME, seedString));
        }

        return print.toString();
    }

    private static String getSeedString(ExceptionalOfficerFilter exceptionalFilter, CoronalTapFilter coronalTapFilter, StringBuilder filterShorthand, int printHashCode) {
        String seedString = Global.getSector().getSeedString() + ": ";
        if (exceptionalFilter.exceptionalFilterPass) seedString += "{!EO}";
        if (coronalTapFilter.sameTesseractVariants) seedString += "{!TV}";
        if (!filterShorthand.isEmpty()) seedString += "{%s}".formatted(filterShorthand);
        if (!exceptionalFilter.exceptionalShorthand.isEmpty())
            seedString += " " + exceptionalFilter.exceptionalShorthand;
        seedString += " (%s)".formatted(coronalTapFilter.variantShorthand);
        seedString += " " + printHashCode;
        return seedString;
    }
}