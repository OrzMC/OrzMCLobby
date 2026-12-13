package cn.jokerhub.orzmclobby.lifecycle;

/** 什么都不做（只观测/灰度，或该方向未配置）。 */
public final class NoneAction implements LifecycleAction {

    public static final NoneAction INSTANCE = new NoneAction();

    @Override
    public String mode() {
        return "none";
    }

    @Override
    public boolean perform() {
        return true;
    }

    @Override
    public String describe() {
        return "none";
    }
}
