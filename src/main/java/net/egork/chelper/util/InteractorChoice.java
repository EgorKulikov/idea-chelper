package net.egork.chelper.util;

import net.egork.chelper.task.Task;
import net.egork.chelper.tester.ExternalInteractor;
import net.egork.chelper.tester.Interactor;
import net.egork.chelper.tester.RunTwiceInteractor;
import net.egork.chelper.tester.RunTwiceMultiInteractor;
import net.egork.chelper.tester.StdinInteractor;

/**
 * The interactor of a task as the dialog of the task offers it: the same choices, under the same titles,
 * as a Rust, C++ or Python task has. What a choice means for a Java or Kotlin task is which class its
 * interactor is.
 */
public enum InteractorChoice {
    NONE("None: the task is not interactive"),
    /** {@link StdinInteractor}. */
    CONSOLE("Default: you type what the solution reads"),
    /** {@link ExternalInteractor}, which runs the command line the task has in externalInteractor. */
    EXTERNAL("External: a program of the problem setters"),
    /** A class of the user, made from the interactor template. */
    CUSTOM("Custom interactor"),
    /** A class made from the run twice template, or one of the ready-made ones. */
    RUN_TWICE("Run twice");

    public final String title;

    InteractorChoice(String title) {
        this.title = title;
    }

    @Override
    public String toString() {
        return title;
    }

    /** The choice the dialog shows for a task. */
    public static InteractorChoice of(Task task) {
        return task.interactive ? ofInteractor(task) : NONE;
    }

    /**
     * The choice the interactor of the task stands for, were the task interactive. A class made from the
     * run twice template is known by the task saying so (runTwice in its file): the dialog writes that down
     * when the choice is made, and neither the name of the class nor what is in it has to stay as it was.
     */
    public static InteractorChoice ofInteractor(Task task) {
        String interactor = task.interactor;
        // tasks from before interactors became an interface name the old default class
        if (interactor == null || interactor.isEmpty() || interactor.equals(Interactor.class.getName())
                || interactor.equals(StdinInteractor.class.getName())) {
            return CONSOLE;
        }
        if (interactor.equals(ExternalInteractor.class.getName())) {
            return EXTERNAL;
        }
        if (task.runTwice || interactor.equals(RunTwiceInteractor.class.getName())
                || interactor.equals(RunTwiceMultiInteractor.class.getName())) {
            return RUN_TWICE;
        }
        return CUSTOM;
    }

    /**
     * The task with this choice made.
     *
     * @param interactorClass the class of the interactor, for the choices that have one of the user's
     * @param command         the command line of the program of the problem setters, for {@link #EXTERNAL}
     */
    public Task apply(Task task, String interactorClass, String command) {
        switch (this) {
            case NONE:
                // the class stays, for the day the task is interactive again; a command does not
                return task.setInteraction(false, task.interactor, null, task.runTwice);
            case CONSOLE:
                return task.setInteraction(true, StdinInteractor.class.getName(), null, false);
            case EXTERNAL:
                return task.setInteraction(true, ExternalInteractor.class.getName(), command, false);
            case RUN_TWICE:
                return task.setInteraction(true, interactorClass, null, true);
            default:
                return task.setInteraction(true, interactorClass, null, false);
        }
    }

    /** What keeps the dialog from being accepted with this choice, or null. */
    public String problem(String interactorClass, String command) {
        if (this == EXTERNAL && (command == null || command.trim().isEmpty())) {
            return "The command that runs the program of the problem setters";
        }
        if ((this == CUSTOM || this == RUN_TWICE) && (interactorClass == null || interactorClass.trim().isEmpty())) {
            return "The class of the interactor";
        }
        return null;
    }

    /** The name a new interactor class of a task gets unless another is typed. */
    public String defaultClassName(String taskClass) {
        return Utilities.getSimpleName(taskClass) + (this == RUN_TWICE ? "RunTwice" : "Interactor");
    }
}
