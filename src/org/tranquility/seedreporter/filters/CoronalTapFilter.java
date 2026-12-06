package org.tranquility.seedreporter.filters;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import org.lwjgl.util.vector.Vector2f;
import org.tranquility.seedreporter.SEEDUtils;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

public class CoronalTapFilter {
    public StringBuilder variantShorthand = new StringBuilder("(");
    public boolean sameDefenderVariants = false;

    public StringBuilder run(Vector2f center, Iterable<StarSystemAPI> starSystems) {
        StringBuilder print = new StringBuilder();
        Set<String> variants = new HashSet<>();
        for (StarSystemAPI system : starSystems) {
            print.append("%s - %s\n".formatted(SEEDUtils.getHyperspaceCoordinates(center, system), system.getName()));

            for (SectorEntityToken entity : system.getAllEntities()) {
                if (!entity.hasTag(Tags.CORONAL_TAP)) continue;

                CampaignFleetAPI defenders;
                try {
                    defenders = SEEDUtils.generateSalvageDefenders(entity);
                } catch (RuntimeException e) {
                    print.append("  Error occured while generating defenders for this Coronal Hypershunt; skipping defender printing\n");
                    continue;
                }
                if (defenders == null || defenders.getMembersWithFightersCopy() == null) continue;

                for (FleetMemberAPI member : defenders.getMembersWithFightersCopy().stream().sorted(Comparator.comparing(o -> o.getVariant().getHullVariantId())).toList()) {
                    ShipVariantAPI variant = member.getVariant();
                    String variantId = variant.getHullVariantId();
                    variants.add(variantId);
                    print.append("  %s (%s)\n".formatted(variant.getDisplayName(), variantId));
                    variantShorthand.append(variantId.charAt(variantId.indexOf("_") + 1)).append(variantId.charAt(variantId.length() - 1));
                }
            }
        }
        variantShorthand.append(")");
        if (variants.size() == 1) sameDefenderVariants = true;

        return print;
    }
}