package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.live.TestServer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The releases whose real client the movement engine is held to: Mojang's own files, downloaded and checked, never
 * committed or shipped. The libraries come out of the server's jar, which has all that a player without a screen needs.
 */
enum ClientRelease {

    V1_14_4(21, "8c325a0c5bd674dd747d6ebaa4c791fd363ad8a9/client.jar",
            "b3b2a798e2d67b566008fe4a03767ae2c7ff3f8c7ba6751e7b71fc7299672d0a",
            "3dc3d84a581f14691199cf6831b71ed1296a9fdf/server.jar",
            "5ecdedab3a6e129321a444490d0a467c25ea702a24a99cebe3b6aed41f8f5729",
            "6073e4ba6949217eb708c4512be2ccc1850a603f/client.txt",
            "2dd53a5e70ba493cf6e33c0fc52bbdf4c57f9429c7a13842565aa825fd44d910"),
    V1_15_2(21, "e3f78cd16f9eb9a52307ed96ebec64241cc5b32d/client.jar",
            "4a73008a73f3824b7c711750a5a37556df8614f193c0a531e292dad159a73a7c",
            "bb2b6b1aefcd70dfd1892149ac3a215f6c636b07/server.jar",
            "80cf86dc2004ec6a2dc0183d1c75a9af3ba0669f7c332e4247afb1d76fb67e8a",
            "1fbf9f0bc9c326af859b3ccf71c2a8f5edc47ef8/client.txt",
            "65ad295b6cf63821f5d8f961c128128475e6d39386358d22eb238a3ce6e31777"),
    V1_16_1(21, "c9abbe8ee4fa490751ca70635340b7cf00db83ff/client.jar",
            "b4831e7b63b10588ff06ea86322108d916c536446f3aea3ae988b7fe3e1f66ef",
            "a412fd69db1f81db3f511c1463fd304675244077/server.jar",
            "2782d547724bc3ffc0ef6e97b2790e75c1df89241f9d4645b58c706f5e6c935b",
            "ddf517a4f6750f4c15189de4e03246ae1f916cf5/client.txt",
            "6cc374f819bca44d940f8912044b07bdac3e240a02e37117ae1d4ad63c21409b"),
    V1_16_5(21, "37fd3c903861eeff3bc24b71eed48f828b5269c8/client.jar",
            "00b5ebbc33e95ea88c1ab80601599c9827e9aa861d93ccc2cfcbbfd996e86263",
            "1b557e7b033b583cd9f66746b7a9ab1ec1673ced/server.jar",
            "58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6",
            "374c6b789574afbdc901371207155661e0509e17/client.txt",
            "7931ed6d723eceb1d621d05a76e10ddf643bf468c6ecf1c4ecf377bd72cf8b8c"),
    V1_17_1(21, "8d9b65467c7913fcf6f5b2e729d44a1e00fde150/client.jar",
            "a49b4a56c5bbe15c9ed9fe53efa9a591f265a1f5ba7d6aa9739a58ea7a92b79d",
            "a16d67e5807f57fc4e550299cf20226194497dc2/server.jar",
            "e8c211b41317a9f5a780c98a89592ecb72eb39a6e475d4ac9657e5bc9ffaf55f",
            "e4d540e0cba05a6097e885dffdf363e621f87d3f/client.txt",
            "2b28ded68f8602aaf2f35ef92dd10ee41ba2cf9723e29570155d60e1723848e9"),
    V1_18_2(21, "2e9a3e3107cca00d6bc9c97bf7d149cae163ef21/client.jar",
            "1d09e3639644b6b2254499469d0765cc005a286d19f3fa595b0ed8fb07971ec7",
            "c8f83c5655308435b3dcf03c06d9fe8740a77469/server.jar",
            "57be9d1e35aa91cfdfa246adb63a0ea11a946081e0464d08bc3d36651718a343",
            "a661c6a55a0600bd391bdbbd6827654c05b2109c/client.txt",
            "a2aa6ee1030bfef79e9b2e08e79de1637fdd7ecb5bf8891cf2e9a4b186042543"),
    V1_19_2(21, "055b30d860ead928cba3849ba920c88b6950b654/client.jar",
            "e1ac65de9b471b6916cc457fdcff00c1bafac17027aa79100c4df893b3d956db",
            "f69c284232d7c7580bd89a5a4931c3581eae1378/server.jar",
            "b26727069ef5f61c704add9a378ac90e3d271fd7876c0bd3dcfbe9fd0bec4d96",
            "8e8c9be5dc27802caba47053d4fdea328f7f89bd/client.txt",
            "c5db94c44c1ce6c5d3bfce64152831090310c202f4abe4375adbb3454afcec76"),
    V1_19_3(21, "977727ec9ab8b4631e5c12839f064092f17663f8/client.jar",
            "b7228c23dbc8988129561af3918dd469577de842d2eb3c7dabe00316bf9a44d6",
            "c9df48efed58511cdd0213c56b9013a7b5c9ac1f/server.jar",
            "4ebd3ad142512953d0193ae3a1d1a30c896907de7c68780977151f6cc79f1e1b",
            "42366909cc612e76208d34bf1356f05a88e08a1d/client.txt",
            "f72a4675ae77fa16966a0338567e30ee3a64bb7476932e264e8b25937f664a1b"),
    V1_19_4(21, "958928a560c9167687bea0cefeb7375da1e552a8/client.jar",
            "0e79cf7f07c107e9a1fe22ed703e472372b44149e64114944f0811abbd25f3ec",
            "8f3112a1049751cc472ec13e397eade5336ca7ae/server.jar",
            "a524a10da550741785c8c3a0fb39047f106b0c7c2cfa255e8278cb6f1abe3f53",
            "f14771b764f943c154d3a6fcb47694477e328148/client.txt",
            "5ef270b938f89cfc77371e0deee9f9044c41d9a373fa11dcb1fd1923272c4606"),
    V1_20_1(21, "0c3ec587af28e5a785c0b4a7b8a30f9a8f78f838/client.jar",
            "56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f",
            "84194a2f286ef7c14ed7ce0090dba59902951553/server.jar",
            "3af73a9dc5a102e38147946360dd27d4d70bae7055bf91cf2151cd5d121b79e0",
            "6c48521eed01fe2e8ecdadbd5ae348415f3c47da/client.txt",
            "67bfc33ef0c7103f002d6ac134f8eddd3d67e2ce45d266e83816d1a2e2c9b01d"),
    V1_20_2(21, "82d1974e75fc984c5ed4b038e764e50958ac61a0/client.jar",
            "fa1a19be56a506426308abbc1cad85f299a7fc6dae4335559351ba0246713fda",
            "5b868151bd02b41319f54c8d4061b8cae84e665c/server.jar",
            "1daee4838569ad46e41f0a6f459684c500c7f2685356a40cfb7e838d6e78eae8",
            "5c292ff7d3161977041116698e295083fd5ec8f5/client.txt",
            "d4e2eb2b32ae7bd2e95ea3a8391813a7b6795e20884cf01d989dce68f906e2fd"),
    V1_20_4(21, "fd19469fed4a4b4c15b2d5133985f0e3e7816a8a/client.jar",
            "9221ab461a491bf9661cd8e773a5e662aaa43d600fa7970b8c12bbfb0431b838",
            "8dd1a28015f51b1803213892b50b7b4fc76e594d/server.jar",
            "c03fa6f39daa69ddf413c965a3a83084db746a7a138ce535a693293b5472d363",
            "be76ecc174ea25580bdc9bf335481a5192d9f3b7/client.txt",
            "ad03c803d866062909dd378ed5f1611687dc0ed0a76cc7fd57e968a99d641e5f"),
    V1_20_6(21, "05b6f1c6b46a29d6ea82b4e0d42190e42402030f/client.jar",
            "02dfd345ac1ad55692d5dbc8486ac7e4fea72cd54ac494a79cd48963048e56b2",
            "145ff0858209bcfc164859ba735d4199aafa1eea/server.jar",
            "c6d01d018ca782e506f0ec60652d47fd565078be9122b625c1681bc86c29c7ec",
            "de46c8f33d7826eb83e8ef0e9f80dc1f08cb9498/client.txt",
            "27f4ef3a9362e9874e2c33edac981b6f485ad97f92c4e35b497525b646aae745"),
    V1_21_1(21, "30c73b1c5da787909b2f73340419fdf13b9def88/client.jar",
            "499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99",
            "59353fb40c36d304f2035d51e7d6e6baa98dc05c/server.jar",
            "e3bc55693e93cda0188f2e60aea28113fc647c5e85a15fa3d1b347349231b4bb",
            "2244b6f072256667bcd9a73df124d6c58de77992/client.txt",
            "140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec"),
    V1_21_3(21, "6f67d19b4467240639cb2c368ffd4b94ba889705/client.jar",
            "25190c556bc56d11070638ccab3b3c6efd76bb9684c92a2680a4de01c3c7138b",
            "45810d238246d90e811d896f87b14695b7fb6839/server.jar",
            "e153b89b02c0839cdf5e8c1d57c80dd42a3fffb80c60817632080c041bf8afb5",
            "42c2292dfc21de314dee5205760332c807cad411/client.txt",
            "e92a9cb01c233075b51a6233d0c22f56dcda3fcab46438d3f7a1781d104dcd41"),
    V1_21_4(21, "a7e5a6024bfd3cd614625aa05629adf760020304/client.jar",
            "c17c450c6e72cc51297daa57ce38f800aa01cf022b743daa21a0512d326d894e",
            "4707d00eb834b446575d89a61a11b5d548d8c001/server.jar",
            "1066970b09e9c671844572291c4a871cc1ac2b85838bf7004fa0e778e10f1358",
            "0cf2a0b7f056da1a5a5dd99fc6dc752f33987150/client.txt",
            "48b502ccc5e855b49da8aa9c0c0d7c565bec54c9f5da3a3664528aff7b9fdf23"),
    V1_21_5(21, "b88808bbb3da8d9f453694b5d8f74a3396f1a533/client.jar",
            "522672ad20b460c02c2e39b6c5035ef6a849af28eb11ab2ac7eb293d395a8c11",
            "e6ec2f64e6080b9b5d9b471b291c33cc7f509733/server.jar",
            "ae7681dadce21b6b4017d28e7eb567d86b6c100a6969994f540b9e54f812dc29",
            "57669731d542f98646772e91a0d68628f9827a5c/client.txt",
            "3907657ade3e61bc8cffb4ca0a1bcba15f57986be4e613900947119364a206e5"),
    V1_21_6(21, "740a125b83dd3447feaa3c5e891ead7fbb21ae28/client.jar",
            "9592df8587d6d3ec0334c873ad432dc76006d6129afdce9a7eac52638339a24a",
            "6e64dcabba3c01a7271b4fa6bd898483b794c59b/server.jar",
            "08abf384c48afb9e822144ad8a99166482857994389269e26c6a04c6c91d9171",
            "848855615bc81e3db1c85e69b6afb150807a1261/client.txt",
            "2ff82b34ce5f849aaafdff51e23b9448c4263881238b780a441fe1061a6fc261"),
    V1_21_8(21, "a19d9badbea944a4369fd0059e53bf7286597576/client.jar",
            "ea74e9c5e92d01f95f3d39196ddb734e19a077a58b4c433c34109487d600276f",
            "6bce4ef400e4efaa63a13d5e6f6b500be969ef81/server.jar",
            "2349d9a8f0d4be2c40e7692890ef46a4b07015e7955b075460d02793be7fbbe7",
            "bdeb624c3aefba11d9d40f34bc96176350b549b6/client.txt",
            "dce035fedcc047ce0306c69892176b5eb9036bcc2845c87198163f12bb1d67ca"),
    V1_21_10(21, "d3bdf582a7fa723ce199f3665588dcfe6bf9aca8/client.jar",
            "e65ca028bc58da12bf8413066c90ecd4d48c94fb351d9bbd22ecdff5c87f9482",
            "95495a7f485eedd84ce928cef5e223b757d2f764/server.jar",
            "5bb64dc47379903e8f288bd6a4b276e889075c5c0f4c0b714e958d835c1874e7",
            "7e62354a697f95cf5e7d5981face0583676a9ef7/client.txt",
            "2a6f53f4c1fd048e8fa956e3a3fbbb0afc02d5bbc23e52a16b328aed61b9bf39"),
    V1_21_11(21, "ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd/client.jar",
            "1473c9489ac50fda3c435049a76a70d61a10b8610db27f5ba9d8756b686cd3bd",
            "64bb6d763bed0a9f1d632ec347938594144943ed/server.jar",
            "f83b8e093865806f931c7e34aae41b177d4c076335263dd124c75d6d65dd1726",
            "031a68bebf55d824f66d6573d8c752f0e1bf232a/client.txt",
            "517799a8485e107e932dc1bd27c002b2d0b9207eb2396b685bcfe6c3321a9fbd"),
    /** From 26.1 on the jar has Mojang's own names. */
    V26_1(25, "191771837687b766537a8c4607cb6fad79c533a1/client.jar",
            "bc6194c61566b587f196090d730698f2191170f7580adb143e4ff839939d3840",
            "3872a7f07a1a595e651aef8b058dfc2bb3772f46/server.jar",
            "98ab064389a8b34d48ac3d4c5ed858dd9433d0dfd1a12e1cbbda916448d92994"),
    V26_2(25, "2dc72797acbc1b63fc16a11c4ac393605f453754/client.jar",
            "40896ee9f1e2bec3c934daac7e93d41e9e3d9c2f8ae0ca366d52ffbfd1afa290",
            "823e2250d24b3ddac457a60c92a6a941943fcd6a/server.jar",
            "cdacdfb25898de5e4b4b0e5ddcc2722f77067e46605709c2d886c000ebb63ec5"),
    V26_3(25, "e877b6a07acd633fb3bb475002175cec036e7b87/client.jar",
            "4508d006323f24fa02876310c192d739af56516eb259000ac50f0909a68c9a2d",
            "33680f5f2ac32864d6d7cf5e56a705fdb3e05f4c/server.jar",
            "d052f14d7a173734fba553711e5b570162e2f2a313267ee31a21b975a679be64"),
    V26_4_1(25, "c51ee711a01fe08367403248f57ab6be85b372ac/client.jar",
            "32a48281531d930e37901a7dda4bfa945f4ad92cbd3bd00308bfcc63a52809a1",
            "20079a472e74225dc17f924ae69eb7710b372f58/server.jar",
            "ca9ff6a1b27e603d4abb3660eb00884019675471f8cfe99a4f4659d2c79ffa96");

    private static final String FILES = "https://piston-data.mojang.com/v1/objects/";

    /** The Java it runs on. */
    final int java;
    private final String[] files;

    ClientRelease(int java, String... files) {
        this.java = java;
        this.files = files;
    }

    /** As Mojang writes it: {@code 1.21.11}. */
    String id() {
        return name().substring(1).replace('_', '.');
    }

    static ClientRelease of(String id) {
        return valueOf("V" + id.replace('.', '_'));
    }

    /** Mojang's names for what the jar calls {@code a}, {@code b}; null for a jar that has them itself. */
    Path names(Path dir) {
        return files.length < 6 ? null : dir.resolve("names.txt");
    }

    /** The client's jar first, then its libraries; all of it in {@code dir} after {@link #download}. */
    static List<Path> jars(Path dir) throws IOException {
        List<Path> jars = new ArrayList<>();
        jars.add(dir.resolve("client.jar"));
        try (var libraries = Files.list(dir.resolve("libraries"))) {
            libraries.sorted().forEach(jars::add);
        }
        return jars;
    }

    void download(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("libraries"));
        TestServer.download(FILES + files[0], files[1], dir.resolve("client.jar"));
        if (files.length == 6) {
            TestServer.download(FILES + files[4], files[5], dir.resolve("names.txt"));
        }
        Path done = dir.resolve("unpacked");
        if (Files.exists(done)) {
            return;
        }
        Path server = TestServer.download(FILES + files[2], files[3], dir.resolve("server.jar"));
        try (ZipFile zip = new ZipFile(server.toFile())) {
            if (zip.getEntry("META-INF/libraries/") == null && zip.getEntry("META-INF/libraries.list") == null) {
                together(zip, dir.resolve("libraries").resolve("libraries.jar"));
            }
            for (ZipEntry e : zip.stream().filter(z -> z.getName().startsWith("META-INF/libraries/")
                    && z.getName().endsWith(".jar")).toList()) {
                Path target = dir.resolve("libraries").resolve(e.getName().substring(e.getName().lastIndexOf('/') + 1));
                try (InputStream in = zip.getInputStream(e)) {
                    Files.write(target, in.readAllBytes());
                }
            }
        }
        Files.delete(server);
        Files.createFile(done);
    }

    /** Until 1.17.1 the server's jar has its libraries' files among its own, which lie in no folder or the game's. */
    private static void together(ZipFile server, Path target) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\nMulti-Release: true\n".getBytes(StandardCharsets.UTF_8));
            for (ZipEntry e : server.stream().filter(z -> !z.isDirectory() && z.getName().indexOf('/') > 0
                    && !z.getName().matches("(net/minecraft|assets|data|META-INF/[^/]*$).*")).toList()) {
                out.putNextEntry(new ZipEntry(e.getName()));
                try (InputStream in = server.getInputStream(e)) {
                    in.transferTo(out);
                }
            }
        }
    }
}
