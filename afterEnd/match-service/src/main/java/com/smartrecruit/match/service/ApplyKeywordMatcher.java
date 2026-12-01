package com.smartrecruit.match.service;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** Checks search intent against public job fields before scoring the resume. */
final class ApplyKeywordMatcher {

    private static final Pattern TECH = Pattern.compile("\\.?[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*(?:[+#]+[0-9]*)?");
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}+");
    private static final Pattern GENERIC_ROLE = Pattern.compile("(?:(?:开发|研发)?(?:实习生|工程师|实习|岗位)|开发|研发)$");
    private static final Pattern DEVELOPMENT_QUERY = Pattern.compile("(?:开发|研发)(?:工程师|实习生?|岗位)?$");
    private static final Pattern DEVELOPMENT_TITLE = Pattern.compile("开发|研发|后端|后台|前端|全栈|程序员|软件工程师|编程|架构师");
    private static final Pattern OTHER_ROLE = Pattern.compile(
            "(?:培训师|讲师|教师|招生|课程销售|课程顾问|销售专员)(?:\\([^)]*\\))?$");
    private static final Pattern ENGLISH_OTHER_ROLE = Pattern.compile(
            "\\b(?:trainer|lecturer|teacher|tutor|sales(?: manager| representative| engineer)?)\\b(?:\\s*\\([^)]*\\))?$");
    private static final Set<String> ENGLISH_DEVELOPMENT_TERMS = Set.of(
            "developer", "programmer", "backend", "frontend", "fullstack", "engineer", "architect");
    private static final Pattern GENERIC_TECH_TITLE = Pattern.compile("(?:初级|中级|高级|资深|校招|应届|实习生?|工程师|技术岗|岗位)+");
    private static final Pattern JAVA_VERSION = Pattern.compile("java(?:se)?[0-9]+(?:[.][0-9]+)*");
    private static final Pattern INTERNSHIP_QUERY = Pattern.compile("实习生?$");
    private static final Pattern INTERNSHIP_EXPERIENCE = Pattern.compile("实习(?:工作)?经验");
    private static final Set<String> ENGLISH_INTERNSHIP_TERMS = Set.of("intern", "internship");
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");

    enum Evidence { TITLE, SKILLS, TITLE_AND_SKILLS }

    private final String phrase;
    private final List<String> tech;
    private final List<String> role;
    private final boolean developmentQuery;
    private final boolean internshipQuery;

    ApplyKeywordMatcher(String keyword) {
        String query = normalize(keyword);
        phrase = compact(query);
        tech = terms(query);
        List<String> hanTerms = HAN.matcher(query).results().map(MatchResult::group).toList();
        role = hanTerms.stream()
                .map(part -> GENERIC_ROLE.matcher(part).replaceFirst(""))
                .filter(part -> !part.isEmpty()).toList();
        developmentQuery = !tech.isEmpty() && !OTHER_ROLE.matcher(phrase).find()
                && hanTerms.stream().anyMatch(part -> DEVELOPMENT_QUERY.matcher(part).find());
        internshipQuery = !tech.isEmpty() && hanTerms.stream().anyMatch(part -> INTERNSHIP_QUERY.matcher(part).find());
    }

    Evidence match(String title, List<String> skills) {
        String titleText = normalize(title);
        String skillsText = normalize(String.join(" ", skills));
        if (matches(titleText)) {
            return Evidence.TITLE;
        }
        if (matches(skillsText)) {
            return Evidence.SKILLS;
        }
        String combined = titleText + " " + skillsText;
        return !tech.isEmpty() && matches(combined) ? Evidence.TITLE_AND_SKILLS : null;
    }

    boolean missesDevelopmentRole(String title) {
        if (!developmentQuery) {
            return false;
        }
        String normalized = normalize(title);
        String text = compact(normalized);
        if (OTHER_ROLE.matcher(text).find() || ENGLISH_OTHER_ROLE.matcher(normalized.strip()).find()) {
            return true;
        }
        List<String> titleTerms = terms(normalized);
        if (DEVELOPMENT_TITLE.matcher(text).find() || titleTerms.stream().anyMatch(ENGLISH_DEVELOPMENT_TERMS::contains)
                || titleTerms.stream().anyMatch(ENGLISH_INTERNSHIP_TERMS::contains)) {
            return false;
        }
        // Titles such as Java实习生 are shorthand for the development role.
        if (!jobTerms(normalized).containsAll(tech)) {
            return true;
        }
        var han = HAN.matcher(text).results().toList();
        if (!han.isEmpty()) {
            return !han.stream().allMatch(term -> GENERIC_TECH_TITLE.matcher(term.group()).matches());
        }
        return !titleTerms.stream().allMatch(term -> tech.contains(term)
                || tech.contains("java") && JAVA_VERSION.matcher(term).matches());
    }

    boolean missesInternshipRole(String title) {
        String text = INTERNSHIP_EXPERIENCE.matcher(normalize(title)).replaceAll("");
        return internshipQuery && !text.contains("实习")
                && terms(text).stream().noneMatch(ENGLISH_INTERNSHIP_TERMS::contains);
    }

    private boolean matches(String text) {
        String compact = compact(text);
        if (tech.isEmpty()) {
            return !phrase.isEmpty() && compact.contains(phrase);
        }
        return jobTerms(text).containsAll(tech) && role.stream().allMatch(compact::contains);
    }

    private static String normalize(String text) {
        return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static String compact(String text) {
        return SPACE.matcher(text).replaceAll("");
    }

    private static List<String> terms(String text) {
        return TECH.matcher(text).results().map(MatchResult::group).toList();
    }

    private static Set<String> jobTerms(String text) {
        Set<String> result = new HashSet<>(terms(text));
        if (result.stream().anyMatch(term -> JAVA_VERSION.matcher(term).matches())) {
            result.add("java");
        }
        return result;
    }
}
