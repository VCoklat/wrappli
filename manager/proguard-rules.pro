# R8 may shrink ARSCLib and apksig: they are called directly, not by reflection. (The JCA providers in use are
# Android's own.) Checked by the release smoke test in docs/RELEASING.md.
-dontwarn java.awt.**
-dontwarn javax.swing.**
