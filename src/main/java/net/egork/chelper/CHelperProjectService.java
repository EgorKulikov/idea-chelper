package net.egork.chelper;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.Service;

/**
 * Lives as long as the project does; everything CHelper starts for a project is disposed with it.
 */
@Service(Service.Level.PROJECT)
public final class CHelperProjectService implements Disposable {
    private boolean activated;

    /**
     * @return true the first time it is called for the project
     */
    public synchronized boolean markActivated() {
        if (activated) {
            return false;
        }
        activated = true;
        return true;
    }

    @Override
    public void dispose() {
    }
}
