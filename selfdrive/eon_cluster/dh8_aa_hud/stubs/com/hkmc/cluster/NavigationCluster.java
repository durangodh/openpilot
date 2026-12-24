package com.hkmc.cluster;

/** Compile-time signatures only; the head unit's com.windriver library has the real class. */
public class NavigationCluster {
    public NavigationCluster(android.content.Context context) {}

    public void updateTBTInfo(int displayType, int sideStreet, float direction, float distance,
            int distanceErr, int combiSideStreet, int scale, int barGraphLevel, int barGraphLevelErr) {}

    public void updateTPCrossroadName(CrossroadName name) {}

    public static final class CrossroadName {
        public String name;
    }
}
