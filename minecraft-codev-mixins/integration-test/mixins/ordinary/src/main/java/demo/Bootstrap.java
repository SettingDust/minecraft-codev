package demo;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public class Bootstrap implements IMixinConfigPlugin {
    private static int starts;

    public void onLoad(String mixinPackage) {
        if ("demo.bootstrap".equals(mixinPackage)) starts++;
        if ("demo.mixin".equals(mixinPackage) && getClass().getResource("/legacy.json") != null) starts++;
    }

    public boolean shouldApplyMixin(String target, String mixin) { return starts == 1; }
    public String getRefMapperConfig() { return null; }
    public List<String> getMixins() { return null; }
    public void acceptTargets(Set<String> own, Set<String> others) {}
    public void preApply(String name, ClassNode node, String mixin, IMixinInfo info) {
        var config = info.getConfig();
        if ("legacy.json".equals(config.getName()) &&
                (!"legacy".equals(config.getDecoration("fabric-modId")) ||
                 !Integer.valueOf(9002).equals(config.getDecoration("fabric-compat")))) {
            throw new AssertionError("Missing Fabric compatibility for " + config.getName());
        }
    }
    public void postApply(String name, ClassNode node, String mixin, IMixinInfo info) {}
}
