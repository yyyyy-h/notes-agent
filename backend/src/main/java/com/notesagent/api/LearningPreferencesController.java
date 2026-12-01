package com.notesagent.api;

import com.notesagent.study.LearningPreferences;
import com.notesagent.study.LearningPreferenceEvidence;
import com.notesagent.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/learning-preferences")
public class LearningPreferencesController {
    private final LearningPreferences.Store store;
    private final LearningPreferenceEvidence evidence;

    public LearningPreferencesController(LearningPreferences.Store store, LearningPreferenceEvidence evidence) {
        this.store = store;
        this.evidence = evidence;
    }

    @GetMapping
    public LearningPreferences read() {
        return store.read(TenantContext.require());
    }

    @PutMapping
    public LearningPreferences save(@Valid @RequestBody LearningPreferences preferences) {
        return store.save(TenantContext.require(), preferences);
    }

    @GetMapping("/suggestions")
    public List<LearningPreferenceEvidence.Suggestion> suggestions() {
        return evidence.suggestions(TenantContext.require());
    }
}
