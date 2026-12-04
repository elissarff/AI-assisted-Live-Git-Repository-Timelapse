package com.timelapse.backend.controller;

import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.timelapse.backend.service.refactoring.ElementEvolutionService;

@RestController
@RequestMapping("/api/repositories/{repoKey}/evolution")
public class ElementEvolutionController {

    private final ElementEvolutionService service;

    public ElementEvolutionController(ElementEvolutionService service) {
        this.service = service;
    }

    @GetMapping
    public ElementEvolutionService.Graph graph(@PathVariable UUID repoKey, @RequestParam String head,
            @RequestParam String path, @RequestParam(required = false) String elementId) throws Exception {
        return service.graph(repoKey, head, path, elementId);
    }

    @PostMapping("/index")
    public Map<String, Object> index(@PathVariable UUID repoKey, @RequestParam String head) throws Exception {
        return service.index(repoKey, head);
    }
}
