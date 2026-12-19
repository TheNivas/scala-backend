package com.platform.controllers

import com.platform.observability.MetricsRegistry
import play.api.mvc.{AbstractController, Action, AnyContent, ControllerComponents}

import javax.inject.{Inject, Singleton}

@Singleton
class MetricsController @Inject() (
    cc: ControllerComponents,
    metricsRegistry: MetricsRegistry
) extends AbstractController(cc) {

  def metrics: Action[AnyContent] = Action {
    Ok(metricsRegistry.renderPrometheusText()).as("text/plain; version=0.0.4; charset=utf-8")
  }
}
