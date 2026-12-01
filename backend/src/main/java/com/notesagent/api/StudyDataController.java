package com.notesagent.api;

import com.notesagent.study.StudyDataAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/study-data")
public class StudyDataController {
    public static final String CAPABILITY = "X-Study-Data-Capability";
    public record Query(@NotBlank @Size(max = 200) String text) {}
    private final StudyDataAccess data;

    public StudyDataController(StudyDataAccess data) {
        this.data = data;
    }

    @PostMapping("/prerequisite")
    public StudyDataAccess.PrerequisiteData prerequisite(@RequestHeader(CAPABILITY) String capability,
                                                          @Valid @RequestBody Query query) {
        return data.prerequisite(capability, query.text());
    }

    @PostMapping("/planning-dependencies")
    public StudyDataAccess.PlanningData planning(@RequestHeader(CAPABILITY) String capability,
                                                 @Valid @RequestBody Query query) {
        return data.planning(capability, query.text());
    }

    @PostMapping("/notes")
    public StudyDataAccess.NoteData notes(@RequestHeader(CAPABILITY) String capability,
                                          @Valid @RequestBody Query query) {
        return data.notes(capability, query.text());
    }
}
