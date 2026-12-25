package com.solarbiscuit.atmosphera.lib.options;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 0.23.0: {@code config/Atmosphera/README.txt}, which says what each file of the folder is for and how to read the comments in
 * them. Written at start-up when it is missing or its text changed, on a client and on a server. Safe on a dedicated server.
 */
public final class ConfigReadme {
    static final String FILE = "README.txt";

    private static final String TEXT = """
            ATMOSPHERA SETTINGS
            ===================

            This folder holds the settings of the Atmosphera mods. The game writes this README again at each start,
            so do not keep notes in it.

            FILES

            atmosphera-client.toml      Atmosphera: sky, night sky, sky events, fog and haze
            lumis-client.toml           Lumis: sun and moon light, shadows, light shafts, colored light, lens effects
            torrente-client.toml        Torrente: water, waves, caustics, puddles, underwater view
            gale-client.toml            Gale: wind, moving plants and leaves, falling leaves
            stratos-client.toml         Stratos: how rain, snow and sandstorms look
            atmospheralib-client.toml   All of them: mods on or off, profiles, support for distant terrain, testing

            gale-server.toml            The world's rules for Gale: wind on gliding players
            stratos-server.toml         The world's rules for Stratos: which weather comes and what it does to players
            lumis-common.toml           The world's rules for Lumis: corals that give light

            A file appears once its mod is installed. The last three count in singleplayer, for the host of a LAN
            world and on a dedicated server. On someone else's server that server's files count.

            profiles/                   Your saved profiles. The game's own presets (Potato, Low, Medium, High) are
                                        not files here
            lumis-dimensions.json       Lumis: the light of each dimension, also of other mods' dimensions
            atmospheralib-ui.json       Which groups of settings you left open in the game. Safe to delete

            vapora-client.toml and vapora-server.toml are left over from before Stratos had its name. Nothing reads
            them any more.

            HOW TO READ A SETTING

            # Thickest haze (in game: Atmosphera > Air and fog)
            # How much of the farthest land clear air may hide, so mountains keep an outline. Rain, sandstorms and
            # blizzards may hide it all, and the edge of the LODs always fades out.
            # 1.0 = 100%. Default: 0.85 (85%). Applies at once.
            #Range: 0.3 ~ 1.0
            haze_limit = 0.85

            - The first line is the name in the game and where to find it: Options > Video Settings, then the page
              and the group. "Only in this file" means the game has no control for it.
            - Lines that start with # are comments. Change only the part after the = sign.
            - 1.0 = 100%: this number is a share or a strength. 0.5 is half, 2.0 is double.
            - Default is what a new file has. Delete a line and the game puts the default back.
            - A choice lists its values, one on each line. Write the value in quotes: style = "RADIANT"
            - A color is written "#RRGGBB", as in web pages: "#FF8800" is orange.
            - A list is written ["first", "second"]; [] is an empty list.

            WHEN A CHANGE APPLIES

            - Files that end in -client.toml: save the file while the game runs, and the change shows within a
              second or two. /atmosphera reload reads all of them again.
            - Some settings rebuild shaders or chunks, so the game pauses for a moment. Their comment says so.
            - The three files with the world's rules: restart the world or the server to be sure.
              /stratos reload reads stratos-server.toml at once.
            - A value outside the range, or one the game cannot read, goes back to the default.

            WHAT A SETTING COSTS

            Costs were measured on an AMD Radeon RX 7900 XTX at 2560x1440 unless the comment names another card.
            For scale: at 60 frames a second, one frame takes 16.7 ms, so 0.1 ms is 0.6% of it. A slower card needs
            more time, often several times as much. The quickest way to a faster game is a lower preset:
            Options > Video Settings > Atmosphera Home.

            START OVER

            Close the game and delete a .toml file here. The game writes a new one with the defaults.
            """;

    private ConfigReadme() {
    }

    static String text() {
        return TEXT.replace("\n", System.lineSeparator());
    }

    /** Writes the file when it is missing or different. A folder that cannot be written is no reason to stop the game. */
    public static void write() {
        try {
            Path file = AtmosPaths.configDir().resolve(FILE);
            String text = text();
            if (!Files.exists(file) || !text.equals(Files.readString(file, StandardCharsets.UTF_8))) {
                AtmosPaths.write(file, text);
            }
        } catch (IOException | RuntimeException e) {
            AtmospheraLib.LOGGER.warn("[Atmosphera] Could not write config/{}/{}: {}", AtmosPaths.FOLDER, FILE, e.toString());
        }
    }
}
