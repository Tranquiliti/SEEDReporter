package org.tranquility.seedreporter.filters;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.SleeperPodsSpecial;
import org.json.JSONArray;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;
import org.tranquility.seedreporter.SEEDUtils;

import java.util.*;

import static com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageSpecialAssigner.MAX_EXCEPTIONAL_PODS_OFFICERS;
import static org.tranquility.seedreporter.SEEDUtils.getHyperspaceCoordinates;

public class ExceptionalOfficerFilter {
    public static Map<String, Set<String>> templateSkillSetMap;
    public static List<Map<String, Integer>> searchTemplateCombinationList;
    private static int minNumExceptionalOfficers = MAX_EXCEPTIONAL_PODS_OFFICERS;

    public StringBuilder exceptionalShorthand = new StringBuilder("[");
    public boolean exceptionalFilterPass = false;

    @SuppressWarnings("unchecked")
    public static void refresh(JSONObject listOfTemplates, JSONArray arrayOfCombinations) {
        // Save the exceptional officer templates
        if (listOfTemplates != null) {
            templateSkillSetMap = new HashMap<>();
            for (Iterator<String> iter = listOfTemplates.keys(); iter.hasNext(); ) {
                String templateId = iter.next();
                Set<String> templateSkills = SEEDUtils.convertJSONArrayToSet(listOfTemplates.optJSONArray(templateId));
                if (templateSkills != null) templateSkillSetMap.put(templateId, templateSkills);
            }
        }

        // Save the template combinations that should be saved
        if (arrayOfCombinations != null) {
            searchTemplateCombinationList = new ArrayList<>(9);
            for (int i = 0; i < arrayOfCombinations.length(); i++) {
                JSONArray combinationsToSearch = arrayOfCombinations.optJSONArray(i);
                if (combinationsToSearch == null) continue;

                if (combinationsToSearch.length() < minNumExceptionalOfficers)
                    minNumExceptionalOfficers = combinationsToSearch.length();

                Map<String, Integer> templateCombination = new HashMap<>();
                for (int j = 0; j < combinationsToSearch.length(); j++) {
                    String templateId = combinationsToSearch.optString(j, null);
                    if (templateId == null) continue;

                    templateCombination.merge(templateId, 1, Integer::sum);
                }
                searchTemplateCombinationList.add(templateCombination);
            }
        }
    }

    public StringBuilder run(Vector2f center) {
        StringBuilder print = new StringBuilder();

        List<SectorEntityToken> salvageWithOfficers = getExceptionalOfficerSalvage();
        exceptionalFilterPass = doesSalvagePassExceptionalFilter(salvageWithOfficers);

        // Printing exceptional officers
        if (salvageWithOfficers.isEmpty()) print.append("No exceptional officer pods found!\n");

        salvageWithOfficers.sort((o1, o2) -> SEEDUtils.compareLocationDistances(o1.getContainingLocation(), o2.getContainingLocation(), center));
        for (SectorEntityToken entity : salvageWithOfficers) {
            PersonAPI officer = ((SleeperPodsSpecial.SleeperPodsSpecialData) entity.getMemoryWithoutUpdate().get(MemFlags.SALVAGE_SPECIAL_DATA)).officer;

            print.append("%s - %s in %s (%s)\n  ".formatted(getHyperspaceCoordinates(center, entity.getContainingLocation()), officer.getName().getFullName(), entity.getFullName(), entity.getContainingLocation().getName()));

            for (MutableCharacterStatsAPI.SkillLevelAPI skill : officer.getStats().getSkillsCopy().stream().sorted(Comparator.comparing(o -> o.getSkill().getName())).toList())
                if (skill.getSkill().isCombatOfficerSkill()) {
                    print.append(skill.getSkill().getName()).append(skill.getLevel() > 1f ? "+, " : ", ");
                    exceptionalShorthand.append(skill.getSkill().getName().charAt(0));
                }
            print.replace(print.length() - 2, print.length(), "\n");
            exceptionalShorthand.append(",");
        }
        print.append("\n");
        if (exceptionalShorthand.length() > 1)
            exceptionalShorthand.replace(exceptionalShorthand.length() - 1, exceptionalShorthand.length(), "]");
        else exceptionalShorthand.append("]");

        int exceptionalCount = Global.getSector().getMemoryWithoutUpdate().getInt("$SleeperPodsSpecialCreator_exceptionalCount");
        exceptionalShorthand.append(":").append(exceptionalCount);
        if (exceptionalCount < MAX_EXCEPTIONAL_PODS_OFFICERS)
            print.append(MAX_EXCEPTIONAL_PODS_OFFICERS - exceptionalCount).append(" more may spawn from newly-generated salvage, like those in distress calls.\n");
        else print.append("No more exceptional officer pods can spawn in this sector!\n");

        return print;
    }

    private List<SectorEntityToken> getExceptionalOfficerSalvage() {
        List<SectorEntityToken> salvage = new ArrayList<>();
        for (StarSystemAPI system : Global.getSector().getStarSystems())
            for (SectorEntityToken entity : system.getAllEntities()) {
                if (!(entity.getMemoryWithoutUpdate().get(MemFlags.SALVAGE_SPECIAL_DATA) instanceof SleeperPodsSpecial.SleeperPodsSpecialData data))
                    continue;

                PersonAPI officer = data.officer;
                if (officer != null && officer.getMemoryWithoutUpdate().getBoolean(MemFlags.EXCEPTIONAL_SLEEPER_POD_OFFICER))
                    salvage.add(entity);
            }

        return salvage;
    }

    private boolean doesSalvagePassExceptionalFilter(List<SectorEntityToken> officersInSalvage) {
        // Skip comparing templates if even the most permissive combination will fail
        if (officersInSalvage.size() < minNumExceptionalOfficers) return false;

        Map<String, Integer> templateCountMap = new HashMap<>();
        for (SectorEntityToken entity : officersInSalvage) {
            PersonAPI officer = ((SleeperPodsSpecial.SleeperPodsSpecialData) entity.getMemoryWithoutUpdate().get(MemFlags.SALVAGE_SPECIAL_DATA)).officer;

            Set<String> officerSkills = new HashSet<>();
            for (MutableCharacterStatsAPI.SkillLevelAPI skill : officer.getStats().getSkillsCopy())
                officerSkills.add(skill.getSkill().getId());

            // Templates which are a subset of another template may get ignored here - that's fine for now
            for (String templateId : templateSkillSetMap.keySet())
                if (officerSkills.containsAll(templateSkillSetMap.get(templateId))) {
                    templateCountMap.merge(templateId, 1, Integer::sum);
                    break;
                }
        }

        for (Map<String, Integer> templateCombination : searchTemplateCombinationList) {
            int numTemplatesPass = 0;
            for (String templateId : templateCombination.keySet())
                if (templateCountMap.containsKey(templateId) && templateCountMap.get(templateId) >= templateCombination.get(templateId))
                    numTemplatesPass++;

            if (numTemplatesPass == templateCombination.size()) return true;
        }
        return false;
    }
}