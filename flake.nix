{
  description = "LibreLuoka native Android development environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs = { self, nixpkgs }:
    let
      system = "x86_64-linux";
      pkgs = import nixpkgs { inherit system; };
    in {
      devShells.${system}.default = pkgs.mkShell {
        packages = with pkgs; [
          android-tools
          cmake
          gcc
          go
          gradle
          jdk21
          jq
          ninja_1_11
          nodejs
          python3
          ripgrep
          unzip
          zip
        ];

        ZLIB_INCLUDE_DIR = "${pkgs.zlib.dev}/include";
        ZLIB_LIB_DIR = "${pkgs.zlib.out}/lib";
        JAVA_HOME = "${pkgs.jdk21}";

        shellHook = ''
          export ANDROID_HOME="''${ANDROID_HOME:-''${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
          export ANDROID_SDK_ROOT="$ANDROID_HOME"
          export JAVA_HOME="${pkgs.jdk21}"
          export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmake/3.22.1/bin:$PATH"
          echo "LibreLuoka dev shell"
          echo "ANDROID_HOME=$ANDROID_HOME"
          echo "JAVA_HOME=$JAVA_HOME"
        '';
      };
    };
}
