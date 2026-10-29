package com.naeilmarket.rocket.bdd;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.IncludeEngines;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

import static io.cucumber.junit.platform.engine.Constants.GLUE_PROPERTY_NAME;

/**
 * src/test/resources/features의 .feature 시나리오를 실행한다(ADR-024).
 * @todo 시나리오는 build.gradle의 cucumber.filter.tags로 기본 실행에서 빠진다.
 */
@Suite
@IncludeEngines("cucumber")
@SelectClasspathResource("features")
@ConfigurationParameter(key = GLUE_PROPERTY_NAME, value = "com.naeilmarket.rocket.bdd")
class RunCucumberTest {

}
