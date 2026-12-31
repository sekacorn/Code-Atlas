package com.codeatlas.cli;

import com.codeatlas.index.AtlasStore;
import com.codeatlas.reporting.OutputFiles;

import java.nio.file.Path;
import java.util.List;

/** Chooses where a command writes, and refuses each place inside the repository before anything is written. */
final class OutputPlaces {

    /** The message is for the user. */
    static final class RefusedPlaceException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        RefusedPlaceException(String message) {
            super(message);
        }
    }

    private OutputPlaces() {
    }

    /**
     * The folder for reports: the one from the option, or a folder in the current folder. When the
     * current folder is in the repository, or the default name is a link, it is {@code safe}.
     */
    static Path reports(Path option, String optionName, String defaultName, Path safe, Path repository) {
        if (option != null) {
            return outside(option, repository, "The report folder", "Choose another folder with " + optionName);
        }
        Path local = Path.of(defaultName).toAbsolutePath().normalize();
        if (!OutputFiles.isInside(local, repository) && !OutputFiles.isLink(local)) {
            return local;
        }
        Path checked = outside(safe, repository, "The report folder", "Choose another folder with " + optionName);
        System.out.println("Note: ./" + defaultName + (OutputFiles.isInside(local, repository)
                ? " would be inside the repository" : " is a link") + ", so the reports go to " + checked);
        return checked;
    }

    /** The path of the index: the one from the option, or the default one in the home folder. */
    static Path index(Path option, Path repository) {
        Path index = option != null ? option : IndexLocations.defaultIndexFor(repository);
        AtlasStore.requireUsablePath(index);
        Path checked = outside(index, repository, "The index", "Choose another place with --index");
        for (String ending : List.of(".mv.db", ".trace.db", ".lock.db")) {
            Path file = Path.of(checked + ending);
            if (OutputFiles.isLink(file)) {
                throw new RefusedPlaceException("The index file " + file + " is a link. Choose another place with --index.");
            }
        }
        return checked;
    }

    static Path outside(Path place, Path repository, String what, String advice) {
        if (OutputFiles.isInside(place, repository)) {
            throw new RefusedPlaceException(what + " " + place.toAbsolutePath().normalize() + " is inside the repository "
                    + repository.toAbsolutePath().normalize() + ". Code Atlas does not write there. " + advice + ".");
        }
        return place.toAbsolutePath().normalize();
    }
}
