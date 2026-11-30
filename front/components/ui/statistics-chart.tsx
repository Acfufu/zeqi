"use client"

import Chart, { type ChartDataset } from "chart.js/auto"
import { useEffect, useRef } from "react"

type ChartType = "pie" | "bar" | "line"
const PIE_COLORS = [
  "#3b82f6", "#10b981", "#f59e0b", "#ef4444", "#6366f1",
  "#22c55e", "#fb7185", "#a78bfa", "#f97316", "#06b6d4",
]

export function StatisticsChart({
  type,
  labels,
  data,
  title,
  color = "#3b82f6",
  colors,
}: {
  type: ChartType
  labels: string[]
  data: number[]
  title?: string
  color?: string
  colors?: string[]
}) {
  const canvasRef = useRef<HTMLCanvasElement>(null)

  useEffect(() => {
    const ctx = canvasRef.current?.getContext("2d")
    if (!ctx) return

    const barColors = type === "bar" && colors?.length ? colors.slice(0, data.length) : color
    const dataset: ChartDataset<ChartType, number[]> = {
      label: title || "",
      data,
      backgroundColor: type === "pie"
        ? (colors?.length ? colors : PIE_COLORS).slice(0, labels.length)
        : barColors,
      borderColor: type === "pie" ? undefined : barColors,
      ...(type === "line" ? { fill: false, pointBackgroundColor: color, pointBorderColor: color } : {}),
    }
    try {
      const chart = new Chart<ChartType, number[], string>(ctx, {
        type,
        data: { labels, datasets: [dataset] },
        options: {
          responsive: true,
          maintainAspectRatio: false,
          plugins: {
            legend: { display: type === "pie" },
            title: { display: Boolean(title), text: title },
          },
          scales: type !== "pie" ? { x: { ticks: { autoSkip: true } }, y: { beginAtZero: true } } : undefined,
        },
      })
      return () => chart.destroy()
    } catch (error) {
      console.error("Failed to create chart:", error)
    }
  }, [type, labels, data, title, color, colors])

  return <canvas ref={canvasRef} className="w-full h-64" />
}
