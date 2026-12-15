package com.jh.knowledgeos.dto;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Size;

/** Describes the supported inputs for external knowledge retrieval. */
public class ExternalRetrievalRequest {
    @NotBlank
    @Pattern(regexp = "KB_[A-Za-z0-9_-]{1,124}")
    private String knowledgeBaseId;

    @NotBlank
    @Size(max = 8192)
    private String question;

    @Min(1)
    @Max(100)
    private Integer topK;

    public String getKnowledgeBaseId() {
        return knowledgeBaseId;
    }

    public void setKnowledgeBaseId(String knowledgeBaseId) {
        this.knowledgeBaseId = knowledgeBaseId;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public Integer getTopK() {
        return topK;
    }

    public void setTopK(Integer topK) {
        this.topK = topK;
    }
}
