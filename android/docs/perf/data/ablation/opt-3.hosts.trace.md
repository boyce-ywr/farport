trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     103.0     1.27     2.11
AndroidOwner:measureAndLayout                           124      59.6     0.48     0.92
animation                                                73      51.2     0.70     1.15
compose:lazy:prefetch:compose                            45      37.4     0.83     1.16
traversal                                                81      27.1     0.33     0.89
Compose:recompose                                        45      27.0     0.60     0.97
draw-VRI[MainActivity]                                   81      26.5     0.33     0.88
compose:lazy:prefetch:execute:urgent                     15      25.4     1.69     2.25
input                                                    81      24.3     0.30     0.53
VRI[MainActivity]                                        81      24.1     0.30     0.53
Record View#draw()                                       81      21.8     0.27     0.82
compose:lazy:prefetch:measure                            45      21.0     0.47     0.76
AndroidOwner:draw                                        81      19.5     0.24     0.80
AndroidOwner:onTouch                                     96      19.2     0.20     0.56

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     490.4     6.05     7.70
Drawing  0.00  0.00 #.00 #.00                            81     483.2     5.97     7.57
eglSwapBuffersWithDamageKHR                              81     446.5     5.51     6.96
egl::Surface::swapWithDamage                             81     445.9     5.51     6.95
WindowSurfaceVk::swapImpl                                81     445.6     5.50     6.95
WindowSurfaceVk::present                                 81     445.4     5.50     6.94
QueuePresentKHR                                          81     440.1     5.43     6.85
flush commands                                           81      23.0     0.28     0.45
~GraphicBuffer                                           81      17.7     0.22     0.48
freeBuffer                                               81      17.6     0.22     0.48
queueBuffer                                             162      16.3     0.10     0.17
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.8     0.08     0.17
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       6.9     0.09     0.14
ContextVk::flushAndSubmitCommands                       162       5.6     0.03     0.12
